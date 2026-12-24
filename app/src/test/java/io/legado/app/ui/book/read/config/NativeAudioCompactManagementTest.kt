package io.legado.app.ui.book.read.config

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import io.legado.app.constant.PreferKey
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.speech.HttpTtsCustomGroup
import io.legado.app.help.readaloud.speech.SpeechRoute
import io.legado.app.help.readaloud.speech.SpeechVoiceEngineGroup
import io.legado.app.help.readaloud.speech.SpeechVoiceOption
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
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
import java.io.File
import java.time.Duration

/** Actual Android ComposeView, matching this project's JVM-native QA fixture convention. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeAudioCompactManagementTest {
    @Before fun nativeOnly() {
        assumeTrue("Requires -PnativeQaResources=true", System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun materialLight() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun materialDark() = verify(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixLight() = verify(UiDesignEngine.MIUIX, false)
    @Test fun miuixDark() = verify(UiDesignEngine.MIUIX, true)

    private fun verify(engine: UiDesignEngine, night: Boolean) {
        for (large in listOf(false, true)) {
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
            val width = ((if (large) 240 else 340) * density).toInt()
            val height = (440 * density).toInt()
            val labels = listOf("配置", "+ 新建实例", "诊断", "刷新音色")
            val clicks = mutableListOf<Int>()
            val service = HttpTtsCustomGroup("service-a", "合成服务")
            val catalog = listOf("9001", "9002").mapIndexed { index, id ->
                SpeechVoiceEngineGroup(
                    key = "http:$id", title = "音源 ${index + 1}", subtitle = "",
                    engineType = SpeechRoute.ENGINE_HTTP, engineValue = id,
                    options = listOf(SpeechVoiceOption("v:$id", SpeechRoute.ENGINE_HTTP, id, "音源 ${index + 1}", "音色 ${index + 1}", "voice-$id")),
                    loginKey = id
                )
            }
            val membership = mapOf(9001L to service.id, 9002L to service.id)
            val clickedRoutes = mutableListOf<SpeechRoute>()
            try {
                val mode = if (night) "2" else "1"
                prefs.edit().putString(PreferKey.themeMode, mode).commit()
                AppConfig.themeMode = mode
                AppConfig.isEInkMode = false
                UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(
                    engine = engine, colorMode = UiDesignColorMode.SEED, glass = false
                ))
                frame.addView(host, FrameLayout.LayoutParams(width, height))
                activity.setContentView(frame)
                host.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(density, if (large) 1.5f else 1f)) {
                        LegadoComposeTheme {
                            val palette = rememberAppManagementPalette().miuix
                            var expanded by remember { mutableStateOf(false) }
                            Column {
                                AudioCompactActions {
                                    labels.forEachIndexed { index, label ->
                                        AudioCompactAction(label, palette) { clicks.add(index) }
                                    }
                                    AudioCompactAction("不可用", palette, enabled = false) { clicks.add(-1) }
                                }
                                val entries = buildHttpServiceEntries(
                                    catalog, catalog, listOf(service), membership,
                                    expandedServiceIds = if (expanded) setOf(service.id) else emptySet()
                                )
                                entries.forEach { entry ->
                                    when (entry) {
                                        is HttpServiceListEntry.Header -> HttpServiceHeader(
                                            name = entry.service.name, sourceCount = entry.totalSourceCount,
                                            voiceCount = entry.totalVoiceCount, matchCount = entry.members.size,
                                            expanded = entry.expanded, alwaysExpanded = entry.forcedExpanded,
                                            selected = true, onToggle = { expanded = !expanded }
                                        )
                                        is HttpServiceListEntry.Source -> AudioCompactAction(entry.group.title, palette) {
                                            clickedRoutes.add(entry.group.options.single().toRoute())
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                fun settle() {
                    repeat(12) {
                        Snapshot.sendApplyNotifications()
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        frame.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                        frame.layout(0, 0, width, height)
                    }
                }
                settle()
                val allNodes = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
                fun node(label: String) = allNodes.single {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true
                }
                val targets = labels.map(::node)
                val bounds = targets.map { it.boundsInRoot }
                val minPx = 48f * density - 1f
                for (bound in bounds) {
                    assertTrue("Action is smaller than 48dp: $bound", bound.width >= minPx && bound.height >= minPx)
                    assertTrue("Action overflowed the content width: $bound", bound.left >= 0f && bound.right <= width + 1f)
                }
                if (!large) assertEquals("Configure and New instance should share the row", bounds[0].top, bounds[1].top, 1f)
                for (a in bounds.indices) for (b in a+1 until bounds.size) {
                    val r = bounds[a]; val s = bounds[b]
                    assertTrue("Action bounds overlap", r.right <= s.left || s.right <= r.left || r.bottom <= s.top || s.bottom <= r.top)
                }
                assertTrue(SemanticsProperties.Disabled in node("不可用").config)
                targets.forEach { assertTrue(checkNotNull(it.config.getOrNull(SemanticsActions.OnClick)?.action)()) }
                settle()
                assertEquals(labels.indices.toList(), clicks)
                fun currentNodes() = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
                fun serviceNode(action: String) = currentNodes().single {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("$action HTTP 服务 合成服务") == true
                }
                val openedBy = serviceNode("展开")
                assertTrue(openedBy.boundsInRoot.height >= minPx)
                assertTrue(openedBy.boundsInRoot.width >= minPx)
                assertTrue(currentNodes().none {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "音源 1" || text.text == "音源 2" } == true
                })
                assertTrue(checkNotNull(openedBy.config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle()
                val voiceButtons = listOf("音源 1", "音源 2").map { label ->
                    currentNodes().single { it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == label } == true }
                }
                voiceButtons.forEach { assertTrue(checkNotNull(it.config.getOrNull(SemanticsActions.OnClick)?.action)()) }
                assertEquals(listOf("9001", "9002"), clickedRoutes.map { it.engineValue })
                assertEquals(listOf("voice-9001", "voice-9002"), clickedRoutes.map { it.toneID })
                assertTrue(checkNotNull(serviceNode("收起").config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle()
                assertTrue(currentNodes().none {
                    it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "音源 1" || text.text == "音源 2" } == true
                })
                // Capture the actual expanded service header alongside the compact management actions.
                assertTrue(checkNotNull(serviceNode("展开").config.getOrNull(SemanticsActions.OnClick)?.action)())
                settle()
                System.getProperty("native.qa.preview.dir")?.let { path ->
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    try {
                        frame.draw(Canvas(bitmap))
                        val dir = File(path).apply { mkdirs() }
                        val name = "audio-compact-${engine.name}-${if (night) "dark" else "light"}-${if (large) "large" else "normal"}.png"
                        File(dir, name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    } finally { bitmap.recycle() }
                }
            } finally {
                host.disposeComposition()
                owner.pause().stop().destroy()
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
    }

    private fun findRoot(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findRoot(v.getChildAt(i))?.let { return it }
        return null
    }
}
