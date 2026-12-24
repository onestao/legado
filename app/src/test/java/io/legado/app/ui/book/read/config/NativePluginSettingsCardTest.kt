package io.legado.app.ui.book.read.config

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.plugin.InstalledTtsPluginInfo
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsPluginStatus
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
import splitties.init.injectAsAppCtx
import java.io.File
import java.time.Duration

/** The actual PluginCard, with a synthetic API v2 provider in the real manager. No external APK/network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativePluginSettingsCardTest {
    @Before fun nativeOnly() {
        assumeTrue("Requires -PnativeQaResources=true", System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun materialLight() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false)
    @Test fun miuixDarkLargeFont() = verify(UiDesignEngine.MIUIX, true, true)

    @Test fun materialContextualCopy() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false, false, copyOnly = true)

    @Suppress("UNCHECKED_CAST")
    private fun verify(engine: UiDesignEngine, night: Boolean, large: Boolean, copyOnly: Boolean = false) {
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
        val width = ((if (large) 280 else 360) * density).toInt()
        val height = (780 * density).toInt()
        val code = "native_ui_qa_engine"
        val pkg = "test.legado.plugin"
        val engineName = "语音引擎"
        val signature = "0123456789abcdef".repeat(4)
        val provider = object : TtsEngineProvider, TtsCustomConfigActivityProvider {
            override val descriptor = TtsEngineDescriptor(engineCode = code, displayName = engineName,
                mode = TtsEngineMode.ONLINE)
            override fun customConfigEntry(engineCode: String) = TtsCustomConfigEntry(
                activityClass = ".CustomSettings", actionLabel = "高级配置"
            )
            override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData =
                error("No synthesis in this native QA fixture")
        }
        fun field(name: String) = TtsPluginManager.javaClass.getDeclaredField(name).apply { isAccessible = true }
            .get(TtsPluginManager)
        val providers = field("providerMap") as MutableMap<String, TtsEngineProvider>
        val owners = field("providerOwnerPackageMap") as MutableMap<String, String>
        val oldProvider = providers.put(code, provider)
        val oldOwner = owners.put(code, pkg)
        val entryCalls = mutableListOf<Unit>()
        val masterCalls = mutableListOf<Boolean>()
        val customCalls = mutableListOf<Pair<String, String>>()
        val clipboard = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("test", "unchanged"))
        try {
            val mode = if (night) "2" else "1"
            prefs.edit().putString(PreferKey.themeMode, mode).commit()
            AppConfig.themeMode = mode
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(
                engine = engine, colorMode = UiDesignColorMode.SEED, glass = false
            ))
            val plugin = InstalledTtsPluginInfo(
                packageName = pkg, displayName = "测试插件", description = "真实插件说明",
                versionName = "2.0.0", versionCode = 200, apiVersion = 2, factoryClass = "TestFactory",
                certSha256 = signature, enabled = true, pinnedCertSha256 = signature,
                status = TtsPluginStatus.LOADED, loadedEngineCodes = listOf(code)
            )
            frame.addView(host, FrameLayout.LayoutParams(width, height))
            activity.setContentView(frame)
            host.setContent {
                CompositionLocalProvider(LocalDensity provides Density(density, if (large) 1.5f else 1f)) {
                    LegadoComposeTheme {
                        var details by remember { mutableStateOf(copyOnly) }
                        val colors = rememberTtsPluginColors()
                        Column(Modifier.fillMaxSize().background(colors.page).verticalScroll(rememberScrollState())) {
                            PluginCard(plugin = plugin, showDetails = details,
                                onOpenDetails = { entryCalls.add(Unit); details = true },
                                catalogVersion = 0L, metadataVersion = 0L, colors = colors, busy = false,
                                diagResults = emptyMap(), diagBusy = emptyMap(),
                                onToggle = { masterCalls.add(it) }, onToggleSubEngine = { _, _, _ -> },
                                onRetrust = {}, onRetryLoad = {}, onOpenConfig = { _, _, _ -> },
                                onLaunchCustomConfig = { id, name -> customCalls.add(id to name) },
                                onCreateInstance = { _, _, _ -> }, onDiagnose = {}, onRefreshSpeakers = { _, _ -> })
                        }
                    }
                }
            }
            fun settle(forcePlacement: Boolean = false) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                // Test host is manually sized (outside normal Activity window traversal).
                // Force one real measure/layout pass for newly swapped detail content.
                if (forcePlacement) {
                    findRoot(host)?.view?.requestLayout()
                    host.forceLayout()
                    frame.forceLayout()
                }
                frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                frame.layout(0, 0, width, height)
            }
            fun nodes() = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            fun List<SemanticsNode>.label(text: String) =
                firstOrNull { it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true }
            fun await(label: String, condition: () -> Boolean) {
                repeat(300) { settle(); if (condition()) return }
                fail("Timed out waiting for $label")
            }
            fun click(node: SemanticsNode) {
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            if (!copyOnly) {
            await("installed plugin card") { findRoot(host) != null && nodes().label("插件与引擎设置") != null }
            val nav = checkNotNull(nodes().label("插件与引擎设置"))
            val master = nodes().single { SemanticsProperties.ToggleableState in it.config }
            val minPx = 48 * density - 1
            assertTrue(nav.boundsInRoot.height >= minPx && nav.boundsInRoot.width >= minPx)
            assertTrue(nav.boundsInRoot.right <= width + 1)
            assertTrue(nav.boundsInRoot.top >= master.boundsInRoot.bottom)
            assertNull(nodes().label("复制指纹"))
            assertNull(nodes().label(signature))
            assertNotNull(nodes().label("v2.0.0 · API v2"))
            capture(frame, width, height, "plugin-settings-${engine.name}-overview")
            click(master)
            assertEquals(listOf(false), masterCalls)
            assertTrue(entryCalls.isEmpty())
            click(nav)
            await("actual settings content") { nodes().label("引擎设置 (1)") != null && nodes().label(signature) != null }
            // New semantics can be published before all newly composed nodes are placed.
            repeat(12) { settle(forcePlacement = true) }
            capture(frame, width, height, "plugin-settings-${engine.name}-detail-before-geometry")
            println("DETAIL BOUNDS: " + listOf("引擎设置 (1)", "高级配置", "插件信息", signature).joinToString { label ->
                "$label = ${nodes().label(label)?.boundsInRoot}"
            })
            await("settings layout placed") {
                listOf("引擎设置 (1)", "高级配置", "插件信息", signature).all { label ->
                    nodes().label(label)?.boundsInRoot?.let { it.width > 0 && it.height > 0 } == true
                }
            }
            capture(frame, width, height, "plugin-settings-${engine.name}-detail")
            assertEquals(1, entryCalls.size)
            assertNull(nodes().label("复制指纹"))
            assertNull(nodes().label("插件与引擎设置"))
            val heading = checkNotNull(nodes().label("引擎设置 (1)"))
            val info = checkNotNull(nodes().label("插件信息"))
            val advanced = checkNotNull(nodes().label("高级配置"))
            assertTrue("Heading must precede advanced action: ${heading.boundsInRoot}; ${advanced.boundsInRoot}",
                heading.boundsInRoot.top < advanced.boundsInRoot.top)
            assertTrue("Advanced action must precede secondary metadata: ${advanced.boundsInRoot}; ${info.boundsInRoot}",
                advanced.boundsInRoot.top < info.boundsInRoot.top)
            assertTrue("Advanced action under 48dp: ${advanced.boundsInRoot}", advanced.boundsInRoot.height >= minPx)
            println("ADVANCED CLICK START")
            click(advanced)
            println("ADVANCED CLICK END")
            assertEquals(listOf(code to engineName), customCalls)
            } else {
                await("already opened settings content") { findRoot(host) != null && nodes().label(signature) != null }
                repeat(12) { settle(forcePlacement = true) }
                capture(frame, width, height, "plugin-signature-context-initial-details")
            }
            val sha = checkNotNull(nodes().label(signature))
            println("SHA TAP START")
            click(sha)
            println("SHA TAP END")
            repeat(12) { settle() }
            println("SHA TAP SETTLED")
            assertEquals("unchanged", clipboard.primaryClip?.getItemAt(0)?.text.toString())
            println("WINDOWS BEFORE LONG CLICK")
            assertNull(windowNodes().label("复制"))
            if (!copyOnly) return
            println("LONG CLICK START")
            assertTrue(checkNotNull(sha.config.getOrNull(SemanticsActions.OnLongClick)?.action)())
            println("LONG CLICK END")
            // Real Popup gets its own window root. Process individual posted tasks rather than
            // idleFor, which may chase recurring Popup position callbacks indefinitely in Robolectric.
            repeat(200) {
                if (windowNodes().label("复制") == null) {
                    Snapshot.sendApplyNotifications()
                    shadowOf(Looper.getMainLooper()).runOneTask()
                }
            }
            assertNotNull("Actual native contextual popup", windowNodes().label("复制"))
            println("POPUP ACTUAL COPY ITEM FOUND")
            click(checkNotNull(windowNodes().label("复制")))
            println("POPUP COPY CLICK END")
            await("whole SHA copied") { clipboard.primaryClip?.getItemAt(0)?.text.toString() == signature }
            println("WHOLE SHA COPIED")
        } finally {
            host.disposeComposition()
            owner.pause().stop().destroy()
            if (oldProvider == null) providers.remove(code) else providers[code] = oldProvider
            if (oldOwner == null) owners.remove(code) else owners[code] = oldOwner
            AppConfig.themeMode = oldMode
            AppConfig.isEInkMode = oldInk
            prefs.edit().also { edit ->
                keys.forEach { edit.remove(it) }
                saved.forEach { (k, v) -> when(v) {
                    is String -> edit.putString(k,v); is Int -> edit.putInt(k,v)
                    is Boolean -> edit.putBoolean(k,v); is Long -> edit.putLong(k,v)
                    is Float -> edit.putFloat(k,v)
                    is Set<*> -> edit.putStringSet(k,v.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }

    private fun windowNodes(): List<SemanticsNode> {
        // A real Compose DropdownMenu is a separate window, not a descendant of the host view.
        val type = Class.forName("android.view.WindowManagerGlobal")
        val global = type.getMethod("getInstance").invoke(null)
        val views = type.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
        return views.filterIsInstance<View>().mapNotNull(::findRoot)
            .flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }
    }

    private fun capture(frame: FrameLayout, width: Int, height: Int, name: String) {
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

    private fun findRoot(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findRoot(view.getChildAt(i))?.let { return it }
        return null
    }
}
