package io.legado.app.ui.book.read.config

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.legado.app.constant.PreferKey
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.speech.PluginSpeakerStatus
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import io.legado.tts.plugin.api.*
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
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemClock
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration

/** Actual host card/row ComposeViews. Synthetic callbacks only; no audition or provider network requests. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativePluginSpeakerManagementTest {
    @Before fun nativeOnly() {
        assumeTrue("Requires -PnativeQaResources=true", System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun materialSpeakerRows() = verifyRows(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false, 390)
    @Test fun materialSpeakerRows360() = verifyRows(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false, 360)
    @Test fun miuixSpeakerRows360() = verifyRows(UiDesignEngine.MIUIX, true, false, 360)
    @Test fun miuixSpeakerRowsNarrowLargeFont() = verifyRows(UiDesignEngine.MIUIX, true, true, 280)

    private fun voice(code: String, name: String) =
        TtsVoicePackSpeaker("speaker:$code", "native_management_qa", code, name, groupName = "内置音色")

    private fun verifyRows(engine: UiDesignEngine, night: Boolean, large: Boolean, widthDp: Int) {
        val callbacks = mutableListOf<String>()
        val active = PluginSpeakerManagementItem("a", voice("a", "冰糖"), PluginSpeakerStatus.ENABLED)
        val disabled = PluginSpeakerManagementItem("b", voice("b", "白桦"), PluginSpeakerStatus.DISABLED)
        val vanished = PluginSpeakerManagementItem("vanished", null, PluginSpeakerStatus.REMOVED)
        withHost(engine, night, large, widthDp, content = {
            var playing by remember { mutableStateOf<String?>(null) }
            val colors = rememberTtsPluginColors()
            listOf(active, disabled, vanished).forEach { item ->
                PluginSpeakerManagementRow(item, listOf("测试标签"), colors, busy = false,
                    previewing = item.code == playing,
                    onPreview = { callbacks.add("preview:${item.code}"); playing = if (playing == item.code) null else item.code },
                    onTune = { callbacks.add("tune:${item.code}") },
                    onToggle = { callbacks.add("toggle:${item.code}") },
                    onRemove = { callbacks.add("remove:${item.code}") })
            }
        }) {
            await("speaker rows placed") { (description("试听 冰糖")?.boundsInRoot?.height ?: 0f) > 0 }
            val play = requiredDescription("试听 冰糖")
            val manage = requiredDescription("管理 冰糖")
            val tune = requiredDescription("调音 冰糖")
            listOf(play, manage, tune).forEach(::touchTarget)
            listOf(play to manage, play to tune, manage to tune).forEach { (a, b) ->
                val x = a.boundsInRoot; val y = b.boundsInRoot
                assertTrue("Overlapping action bounds: $x, $y", x.right <= y.left || y.right <= x.left || x.bottom <= y.top || y.bottom <= x.top)
            }
            val name = requiredText("冰糖").boundsInRoot
            val buttons = listOf(play, tune, manage).map { it.boundsInRoot }
            // The 3 controls are in the same trailing horizontal rail; the visible
            // speaker text occupies the left of the row except at the genuine
            // narrow+large-font boundary, where the whole rail moves below.
            assertTrue(buttons.zipWithNext().all { (a, b) -> a.right <= b.left + 1f })
            assertTrue(buttons.all { kotlin.math.abs(it.center.y - buttons.first().center.y) <= 1f })
            assertTrue("Trailing rail must reach right edge: $buttons", buttons.last().right >= width - 12f * density)
            if (large && widthDp <= 280) {
                assertTrue("Large-font fallback must leave speaker text room", buttons.first().top >= name.bottom - 1f)
            } else {
                assertTrue("Normal width text must sit left of controls: $name / $buttons", name.right <= buttons.first().left + 1f)
                assertTrue("Normal width controls unexpectedly below title", buttons.first().top < name.bottom)
                val next = requiredText("白桦").boundsInRoot
                assertTrue("Speaker row too tall: ${(next.top - name.top) / density}dp", next.top - name.top <= 78f * density)
            }
            capture("speaker-management-${engine.name}-${widthDp}dp-${if (large) "large" else "normal"}-rows")
            click(play)
            // Distinguish real semantics dispatch from a headless frame not yet recomposed.
            assertEquals("Actual preview callback", listOf("preview:a"), callbacks)
            await("active row displays Stop") { description("停止试听 冰糖") != null }
            click(requiredDescription("停止试听 冰糖"))
            assertEquals("Actual stop callback", listOf("preview:a", "preview:a"), callbacks)
            await("active row displays Play") { description("试听 冰糖") != null }
            click(requiredDescription("调音 冰糖"))
            assertEquals(listOf("preview:a", "preview:a", "tune:a"), callbacks)
            assertNull(description("试听 vanished"))
            assertNull(description("管理 vanished"))
            touchTarget(requiredDescription("试听 白桦"))
            val restores = listOf(requiredDescription("恢复 白桦"), requiredDescription("恢复 vanished"))
            assertEquals(2, restores.size)
            restores.forEach { touchTarget(it); click(it) }
            assertEquals(listOf("toggle:b", "toggle:vanished"), callbacks.takeLast(2))
        }
    }

    @Test fun unloadedEngineAuditionDisabled() {
        val code = "missing_unloaded_provider_native_test"
        val reason = checkNotNull(pluginSpeakerPreviewUnavailable(code))
        assertEquals("对应插件未加载，无法试听", reason)
        var previews = 0
        withHost(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false, content = {
            PluginSpeakerManagementRow(
                PluginSpeakerManagementItem("a", voice("a", "冰糖"), PluginSpeakerStatus.ENABLED),
                emptyList(), rememberTtsPluginColors(), busy = false, previewing = false,
                previewUnavailable = reason, onPreview = { previews++ }, onTune = {}, onToggle = {}, onRemove = {})
        }) {
            val disabledDescription = "试听 冰糖 · $reason"
            await("disabled audition affordance") { nodes().any {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(disabledDescription) == true
            } }
            val action = nodes().first {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(disabledDescription) == true
            }
            assertTrue(SemanticsProperties.Disabled in action.config)
            touchTarget(action)
            assertEquals(0, previews)
        }
    }

    @Test fun legacyPendingSpeakerCannotTriggerAuditionOrTuning() {
        var previews = 0
        var tunes = 0
        withHost(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false, content = {
            PluginSpeakerManagementRow(
                PluginSpeakerManagementItem("legacy", voice("legacy", "历史音色"), PluginSpeakerStatus.ENABLED),
                emptyList(), rememberTtsPluginColors(), busy = false, previewing = false,
                pendingReview = true, onPreview = { previews++ }, onTune = { tunes++ },
                onToggle = {}, onRemove = {})
        }) {
            val label = "试听 历史音色 · 来源未核对"
            await("pending source audition disabled") { description(label) != null }
            val action = requiredDescription(label)
            assertTrue(SemanticsProperties.Disabled in action.config)
            assertNull(description("调音 历史音色"))
            assertEquals(0, previews)
            assertEquals(0, tunes)
            assertNotNull(description("管理 历史音色"))
        }
    }

    @Test fun materialSpeakerMenuDisable() = verifyMenu(PluginSpeakerStatus.ENABLED, "停用", "toggle")
    @Test fun materialSpeakerMenuLocalRemove() = verifyMenu(PluginSpeakerStatus.DISABLED, "从本地目录移除", "remove")

    private fun verifyMenu(status: PluginSpeakerStatus, action: String, expected: String) {
        val item = PluginSpeakerManagementItem("a", voice("a", "冰糖"), status)
        val callbacks = mutableListOf<String>()
        withHost(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false, content = {
            PluginSpeakerManagementRow(item, emptyList(), rememberTtsPluginColors(), busy = false, previewing = false,
                onPreview = { callbacks.add("preview") }, onTune = { callbacks.add("tune") },
                onToggle = { callbacks.add("toggle") }, onRemove = { callbacks.add("remove") })
        }) {
            await("speaker management menu anchor") { (description("管理 冰糖")?.boundsInRoot?.height ?: 0f) > 0 }
            click(requiredDescription("管理 冰糖"))
            // Real PopupLayout gets its own Window. Like the existing native
            // discovery fixture, process one task plus the remaining fixed frame time;
            // a queued task alone does not advance paused Choreographer VSYNC.
            await("actual opened speaker popup: $action", modal = true) { windowLabel(action) != null }
            assertNotNull(windowLabel("从本地目录移除"))
            if (status == PluginSpeakerStatus.ENABLED) assertNotNull(windowLabel("停用")) else assertNull(windowLabel("停用"))
            click(checkNotNull(windowLabel(action)))
            assertEquals(listOf(expected), callbacks)
        }
    }

    @Test fun materialActualEngineDetails() = verifyActualEngineDetails(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualEngineDetailsDark() = verifyActualEngineDetails(UiDesignEngine.MIUIX, true)
    @Suppress("UNCHECKED_CAST")
    private fun verifyActualEngineDetails(engine: UiDesignEngine, night: Boolean) {
        val code = "native_management_qa"
        val providerName = "测试服务"
        val provider = object : TtsEngineProvider, TtsCustomConfigActivityProvider, TtsRichConfigProvider, TtsDynamicSpeakerProvider {
            override val descriptor = TtsEngineDescriptor(engineCode = code, displayName = providerName, mode = TtsEngineMode.ONLINE)
            override fun customConfigEntry(engineCode: String) = TtsCustomConfigEntry(activityClass = ".NativeConfig", actionLabel = "音色克隆 / 风格")
            override fun richConfigFields() = listOf(TtsRichConfigField("key", "配置字段"))
            override fun fetchSpeakers(engineConfig: Map<String, String>, packDir: File?, cancellation: TtsCancellationSignal): List<TtsSpeakerDescriptor> =
                error("No real provider call in UI fixture")
            override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData =
                error("No synthesis in UI fixture")
        }
        fun field(name: String) = TtsPluginManager.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(TtsPluginManager)
        val providers = field("providerMap") as MutableMap<String, TtsEngineProvider>
        val owners = field("providerOwnerPackageMap") as MutableMap<String, String>
        val oldProvider = providers.put(code, provider)
        val oldOwner = owners.put(code, "test.plugin")
        val callbacks = mutableListOf<String>()
        try {
            withHost(engine, night, false, content = {
                VoicePackCard(
                    engine = TtsVoicePackEngine(code, name = "测试引擎"), showDetails = true, onOpenDetails = {},
                    speakerCount = 9, catalogVersion = 0L, metadataVersion = 0L, colors = rememberTtsPluginColors(),
                    busy = false, diagResult = null, isDiagnosing = false, onOpenSpeakers = { callbacks.add("speakers") },
                    onOpenConfig = { id, _, fields -> assertEquals(code, id); assertEquals("key", fields.single().key); callbacks.add("config") },
                    onLaunchCustomConfig = { id, _ -> assertEquals(code, id); callbacks.add("advanced") },
                    onRename = { callbacks.add("rename") }, onRefreshSpeakers = { _, _ -> callbacks.add("refresh") },
                    onDiagnose = { callbacks.add("diagnose") }, onClearCache = { _, _ -> callbacks.add("cache") },
                    onDelete = { callbacks.add("delete-confirm-request") }
                )
            }) {
                val labels = listOf("调音 / 发言人", "引擎配置", "音色克隆 / 风格", "重命名", "刷新音色", "诊断", "清缓存", "删除引擎配置")
                await("engine controls placed") { labels.all { (label(it)?.boundsInRoot?.height ?: 0f) > 0 } }
                assertTrue("Detail must not duplicate the app-bar title", nodes().none {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == "测试引擎" } == true
                })
                val targets = labels.map(::requiredLabel)
                targets.forEach(::touchTarget)
                assertTrue(targets[0].boundsInRoot.top < targets[1].boundsInRoot.top)
                assertTrue(targets[1].boundsInRoot.top < targets[3].boundsInRoot.top)
                assertTrue(targets[3].boundsInRoot.top < targets.last().boundsInRoot.top)
                capture("plugin-engine-details-${engine.name}-${if (night) "dark" else "light"}")
                targets.forEach(::click)
                assertEquals(listOf("speakers","config","advanced","rename","refresh","diagnose","cache","delete-confirm-request"), callbacks)
            }
        } finally {
            if (oldProvider == null) providers.remove(code) else providers[code] = oldProvider
            if (oldOwner == null) owners.remove(code) else owners[code] = oldOwner
        }
    }

    private fun withHost(engine: UiDesignEngine, night: Boolean, large: Boolean,
                         widthDp: Int = if (large) 280 else 390,
                         content: @Composable () -> Unit, verify: NativeHost.() -> Unit) {
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val prefs = activity.defaultSharedPreferences
        val oldMode = AppConfig.themeMode
        val oldInk = AppConfig.isEInkMode
        val keys = UiDesignPreferences.keys + PreferKey.themeMode
        val saved = prefs.all.filterKeys { it in keys }
        val frame = FrameLayout(activity)
        val host = ComposeView(activity)
        val density = activity.resources.displayMetrics.density
        val width = (widthDp * density).toInt()
        val height = (780 * density).toInt()
        val oldFramePaused = ShadowChoreographer.isPaused()
        val oldFrameDelay = ShadowChoreographer.getFrameDelay()
        val native = NativeHost(frame, host, width, height, density)
        try {
            // Do not inherit automatic vsync/clock behavior from another native test.
            // Use the same fixed, manually stepped frames as the real player native QA.
            ShadowChoreographer.setPaused(true)
            ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
            val mode = if (night) "2" else "1"
            prefs.edit().putString(PreferKey.themeMode, mode).commit()
            AppConfig.themeMode = mode
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(
                engine = engine, colorMode = UiDesignColorMode.SEED, glass = false, uiFontScale = if (large) 15 else 10))
            frame.addView(host, FrameLayout.LayoutParams(width, height))
            activity.setContentView(frame)
            host.setContent {
                CompositionLocalProvider(LocalDensity provides Density(density, if (large) 1.5f else 1f)) {
                    LegadoComposeTheme {
                        Column(Modifier.fillMaxSize().background(rememberTtsPluginColors().page).verticalScroll(rememberScrollState())) {
                            content()
                        }
                    }
                }
            }
            native.verify()
        } finally {
            try {
                host.disposeComposition()
                owner.pause().stop().destroy()
                AppConfig.themeMode = oldMode
                AppConfig.isEInkMode = oldInk
                prefs.edit().also { edit ->
                    keys.forEach { edit.remove(it) }
                    saved.forEach { (k, v) -> when(v) {
                        is String -> edit.putString(k,v); is Int -> edit.putInt(k,v)
                        is Boolean -> edit.putBoolean(k,v); is Long -> edit.putLong(k,v)
                        is Float -> edit.putFloat(k,v); is Set<*> -> edit.putStringSet(k,v.filterIsInstance<String>().toSet())
                        else -> Unit
                    } }
                }.commit()
            } finally {
                native.close()
                ShadowChoreographer.setFrameDelay(oldFrameDelay)
                ShadowChoreographer.setPaused(oldFramePaused)
            }
        }
    }

    private class NativeHost(val frame: FrameLayout, val host: ComposeView, val width: Int, val height: Int, val density: Float) {
        private val renderBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        private val renderCanvas = Canvas(renderBitmap)
        fun close() { renderBitmap.recycle() }
        fun settle(modal: Boolean = false) {
            Snapshot.sendApplyNotifications()
            val looper = shadowOf(Looper.getMainLooper())
            if (modal || windowViews().any { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" }) {
                val start = SystemClock.uptimeMillis()
                looper.runOneTask()
                val elapsed = (SystemClock.uptimeMillis() - start).coerceAtLeast(0L)
                if (elapsed < 16L) ShadowSystemClock.advanceBy(Duration.ofMillis(16L - elapsed))
            } else looper.idleFor(Duration.ofMillis(16))
            findRoot(host)?.view?.requestLayout()
            host.forceLayout(); frame.forceLayout()
            frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, width, height)
            if (frame.isAttachedToWindow && frame.width > 0 && frame.height > 0) {
                renderBitmap.eraseColor(0)
                frame.draw(renderCanvas)
            }
            if (modal) {
                // WindowManager owns actual popup placement; don't synthesize an attach or node.
                windowViews().filter { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" &&
                    it.width > 0 && it.height > 0 }.forEach { popup ->
                    renderBitmap.eraseColor(0)
                    popup.draw(renderCanvas)
                }
            }
        }
        fun nodes() = findRoot(host)?.semanticsOwner?.getAllSemanticsNodes(true).orEmpty()
        fun label(text: String) = nodes().firstOrNull {
            it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true &&
                SemanticsActions.OnClick in it.config
        }
        fun description(text: String) = nodes().firstOrNull {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(text) == true && SemanticsActions.OnClick in it.config
        }
        fun requiredText(text: String) = checkNotNull(nodes().firstOrNull {
            it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true
        }) { "Missing actual speaker text $text" }
        fun requiredLabel(text: String) = checkNotNull(label(text)) { "Missing actual clickable $text" }
        fun requiredDescription(text: String) = checkNotNull(description(text)) { "Missing actual clickable $text" }
        fun click(node: SemanticsNode) = assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
        fun touchTarget(node: SemanticsNode) {
            val bounds = node.boundsInRoot
            assertTrue("Action under 48dp: $bounds", bounds.height >= 48f*density-1 && bounds.width >= 48f*density-1)
            assertTrue("Action outside viewport: $bounds", bounds.left >= -1f && bounds.right <= width+1f)
        }
        fun await(what: String, modal: Boolean = false, predicate: () -> Boolean) {
            repeat(300) { settle(modal); if (predicate()) return }
            val visibleLabels = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
            fail("Timed out waiting for $what; actual labels=$visibleLabels; popup windows=${windowViews().map { it.javaClass.simpleName }}")
        }
        private fun windowViews(): List<View> {
            val type = Class.forName("android.view.WindowManagerGlobal")
            val global = type.getMethod("getInstance").invoke(null)
            val views = type.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
            return views.filterIsInstance<View>().filter { it.isAttachedToWindow }
        }
        fun windowLabel(text: String): SemanticsNode? {
            return windowViews().filter { it.javaClass.name == "androidx.compose.ui.window.PopupLayout" }
                .mapNotNull(::findRoot).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }.firstOrNull {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true &&
                        SemanticsActions.OnClick in it.config
                }
        }
        fun capture(name: String) {
            System.getProperty("native.qa.preview.dir")?.let { dir ->
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    frame.draw(Canvas(bitmap))
                    File(File(dir).apply { mkdirs() }, "$name.png").outputStream().use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally { bitmap.recycle() }
            }
        }
        companion object {
            private fun findRoot(view: View): ViewRootForTest? {
                if (view is ViewRootForTest) return view
                if (view is ViewGroup) for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
                return null
            }
        }
    }
}
