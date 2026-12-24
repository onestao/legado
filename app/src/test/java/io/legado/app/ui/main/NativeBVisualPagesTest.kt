package io.legado.app.ui.main

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.fragment.app.FragmentActivity
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.Book
import io.legado.app.data.entities.BookGroup
import io.legado.app.data.entities.TtsVoicePackEngine
import io.legado.app.data.entities.TtsVoicePackSpeaker
import io.legado.app.help.config.AppConfig
import io.legado.app.help.readaloud.plugin.InstalledTtsPluginInfo
import io.legado.app.help.readaloud.plugin.TtsPluginManager
import io.legado.app.help.readaloud.plugin.TtsPluginStatus
import io.legado.tts.plugin.api.TtsEngineProvider
import io.legado.tts.plugin.api.TtsEngineDescriptor
import io.legado.tts.plugin.api.TtsEngineMode
import io.legado.tts.plugin.api.TtsSynthesisRequest
import io.legado.tts.plugin.api.TtsCancellationSignal
import io.legado.tts.plugin.api.TtsAudioData
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.book.read.config.AudioResourceManagementActivity
import io.legado.app.ui.book.read.config.TtsVoicePackSpeakersDialog
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.ThemeConfigFragment
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.main.bookshelf.style1.BookshelfFragment1
import io.legado.app.ui.main.my.MyFragment
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.utils.defaultSharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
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

/**
 * Actual production activities/fragments and full speaker composable, with fixture-only books
 * and plugin data entirely in the Robolectric process. No user data, login, provider call, or audition.
 * Native raster evidence is not a physical Android GPU or app-boot result.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeBVisualPagesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        @Suppress("DEPRECATION")
        assertTrue(app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures?.isNotEmpty() == true)
    }

    private fun theme(engine: UiDesignEngine, dark: Boolean) {
        val mode = if (dark) "2" else "1"
        app.defaultSharedPreferences.edit().putString(PreferKey.themeMode, mode).commit()
        AppConfig.themeMode = mode
        AppConfig.isEInkMode = false
        UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine,
            colorMode = UiDesignColorMode.SEED, seedArgb = 0xff983b42.toInt(), uiFontScale = 10, glass = false))
    }

    private fun viewRoots(view: View): List<ViewRootForTest> {
        val roots = mutableListOf<ViewRootForTest>()
        if (view is ViewRootForTest) roots += view
        if (view is ViewGroup) for (i in 0 until view.childCount) roots += viewRoots(view.getChildAt(i))
        return roots
    }
    private fun nodes(root: View) = viewRoots(root).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }
    private fun texts(root: View) = nodes(root).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun settle(root: View, turns: Int = 24) {
        repeat(turns) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 390, 820)
        }
    }
    private fun await(root: View, name: String, check: () -> Boolean) {
        repeat(60) {
            settle(root, 3)
            if (check()) return
            Thread.sleep(20)
        }
        fail("Actual page missing $name, texts=${texts(root)}")
    }
    private fun screenshot(root: View, name: String) {
        val path = System.getProperty("native.qa.preview.dir") ?: return
        val output = File(path).apply { mkdirs() }
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            File(output, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { bitmap.recycle() }
    }

    @Test fun materialActualAppearanceHost() = appearance(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualAppearanceHost() = appearance(UiDesignEngine.MIUIX, true)
    @Test fun materialActualAppearanceDark() = appearance(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualAppearanceLight() = appearance(UiDesignEngine.MIUIX, false)
    @Test @Config(sdk = [35]) fun materialActualAppearanceFragmentApi35() =
        appearanceApi35(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test @Config(sdk = [35]) fun miuixActualAppearanceFragmentApi35() =
        appearanceApi35(UiDesignEngine.MIUIX)
    private fun appearance(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val intent = Intent(app, ConfigActivity::class.java).putExtra("configTag", ConfigTag.THEME_CONFIG)
        val owner = Robolectric.buildActivity(ConfigActivity::class.java, intent).setup()
        try {
            val root = owner.get().findViewById<ViewGroup>(android.R.id.content)
            await(root, "appearance title") { texts(root).any { it == app.getString(R.string.appearance_settings) } }
            awaitAppearanceControls(root, engine)
            screenshot(root, "actual-appearance-$engine-${if (dark) "dark" else "light"}")
        } finally { owner.pause().stop().destroy() }
    }

    private fun awaitAppearanceControls(root: View, engine: UiDesignEngine) {
        val tag = if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) "appearance-palette-preview"
            else "appearance-head:" + UiDesignPreferences.COLOR_MODE
        await(root, tag) { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag } }
    }

    private fun appearanceApi35(engine: UiDesignEngine) {
        theme(engine, false)
        // The SDK35 Robolectric ConfigActivity fixture is nonvisual after the existing
        // AppContextWrapper; BaseActivity.getDisplay fails before inflating any UI.
        // Test the real ThemeConfigFragment and actual controls in FragmentActivity,
        // preserving SDK28/full-Activity tests and the Android36 physical runtime gate.
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(R.style.AppTheme_Light)
        owner.start().resume().visible()
        val root = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(root)
        val fragment = ThemeConfigFragment()
        try {
            activity.supportFragmentManager.beginTransaction().add(root.id, fragment).commitNow()
            awaitAppearanceControls(root, engine)
            val choice = fragment.appearancePageSpec().sections.flatMap { it.items }.single {
                it.key == UiDesignPreferences.COLOR_MODE
            } as SettingChoiceSpec
            assertEquals(setOf("SYSTEM", "EXISTING", "SEED"), choice.options.map { it.value }.toSet())
            screenshot(root, "actual-appearance-fragment-$engine-api35")
            if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) {
                listOf("SYSTEM", "EXISTING", "SEED").forEach { mode ->
                    val selectorTag = "appearance-color:$mode"
                    await(root, selectorTag) { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == selectorTag } }
                    val selector = nodes(root).single { it.config.getOrNull(SemanticsProperties.TestTag) == selectorTag }
                    assertTrue(checkNotNull(selector.config.getOrNull(SemanticsActions.OnClick)?.action)())
                    assertEquals(UiDesignColorMode.valueOf(mode), UiDesignPreferences.read(app).colorMode)
                    settle(root)
                    screenshot(root, "actual-appearance-fragment-$engine-$mode-api35")
                }
            } else {
                val dynamic = nodes(root).first { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-dynamic-switch" }
                val action = dynamic.config.getOrNull(SemanticsActions.OnClick)?.action
                    ?: nodes(root).first { n -> n.config.getOrNull(SemanticsProperties.Role) == androidx.compose.ui.semantics.Role.Switch &&
                        n.boundsInRoot.top >= dynamic.boundsInRoot.top && n.boundsInRoot.bottom <= dynamic.boundsInRoot.bottom }.config.getOrNull(SemanticsActions.OnClick)?.action
                assertTrue(checkNotNull(action)())
                assertEquals(UiDesignColorMode.SYSTEM, UiDesignPreferences.read(app).colorMode)
                settle(root)
                screenshot(root,"actual-appearance-fragment-dynamic-switch-$engine-api35")
                // Same actual page spec's existing chooser callbacks remain the source of truth.
                listOf("EXISTING", "SEED").forEach { mode ->
                    choice.onSelected(mode)
                    assertEquals(UiDesignColorMode.valueOf(mode), UiDesignPreferences.read(app).colorMode)
                }
            }
        } finally { (fragment.view as? ComposeView)?.disposeComposition(); owner.pause().stop().destroy() }
    }

    @Test fun materialActualMyFragment() = my(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualMyFragment() = my(UiDesignEngine.MIUIX, true)
    @Test fun materialActualMyDark() = my(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualMyLight() = my(UiDesignEngine.MIUIX, false)
    private fun my(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(if (dark) R.style.AppTheme_Dark else R.style.AppTheme_Light)
        owner.start().resume().visible()
        try {
            val root = FrameLayout(activity).apply { id = View.generateViewId() }
            activity.setContentView(root)
            activity.supportFragmentManager.beginTransaction().add(root.id, MyFragment()).commitNow()
            await(root, "actual source row") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:bookSourceManage" } }
            screenshot(root, "actual-my-fragment-$engine-${if (dark) "dark" else "light"}")
            val query = nodes(root).first { SemanticsActions.SetText in it.config }
            query.config.getOrNull(SemanticsActions.RequestFocus)?.action?.invoke()
            assertTrue(checkNotNull(query.config.getOrNull(SemanticsActions.SetText)?.action)(AnnotatedString("外观")))
            await(root, "live native search result") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:theme_setting" } }
            screenshot(root, "actual-my-search-$engine")
            val row = nodes(root).first { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:theme_setting" }
            assertTrue(checkNotNull(row.config.getOrNull(SemanticsActions.OnClick)?.action)())
            val intent = checkNotNull(shadowOf(activity).nextStartedActivity)
            assertEquals(ConfigActivity::class.java.name, intent.component?.className)
            assertEquals(ConfigTag.THEME_CONFIG, intent.getStringExtra("configTag"))
            owner.pause().resume()
            await(root, "search result retained after return") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:theme_setting" } }
        } finally { owner.pause().stop().destroy() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun pluginFlow(): MutableStateFlow<List<InstalledTtsPluginInfo>> {
        val field = TtsPluginManager::class.java.getDeclaredField("_pluginsFlow").apply { isAccessible = true }
        return field.get(TtsPluginManager) as MutableStateFlow<List<InstalledTtsPluginInfo>>
    }

    @Test fun materialActualAudioHubRoutes() = audioHub(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualAudioHubRoutes() = audioHub(UiDesignEngine.MIUIX, true)
    @Test fun materialActualAudioHubDark() = audioHub(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualAudioHubLight() = audioHub(UiDesignEngine.MIUIX, false)
    private fun audioHub(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val owner = Robolectric.buildActivity(AudioResourceManagementActivity::class.java).setup()
        val activity = owner.get()
        val fixture = InstalledTtsPluginInfo("test.visual.plugin", "小米 MiMo 语音", "仅本地视觉测试",
            "2.0", 2, 2, "Fixture", "ABCD", true, "ABCD", TtsPluginStatus.LOADED)
        val state = pluginFlow()
        val previous = state.value
        try {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            await(root, "real audio home") { nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "audio-destination:ENGINES" } }
            screenshot(root, "actual-audio-home-$engine")
            AudioResourceManagementActivity.start(activity, AudioResourceManagementActivity.Section.ENGINES)
            await(root, "real engine page") { texts(root).any { it.contains("音源与引擎") } }
            screenshot(root, "actual-engine-page-$engine")
            AudioResourceManagementActivity.start(activity, AudioResourceManagementActivity.Section.PLUGINS)
            state.value = listOf(fixture)
            await(root, "real plugin state") { texts(root).any { it == fixture.displayName } }
            screenshot(root, "actual-plugin-page-$engine")
            assertTrue(texts(root).any { it == "基础信息" })
            assertTrue(texts(root).any { it == "插件与引擎设置" })
            fun clickLabel(label: String) {
                val node = nodes(root).first { n ->
                    n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true &&
                        SemanticsActions.OnClick in n.config
                }
                assertTrue(checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            clickLabel("基础信息")
            await(root,"actual SHA info") { texts(root).contains("签名 SHA-256") }
            screenshot(root,"actual-plugin-basic-information-$engine")
            clickLabel("插件与引擎设置")
            await(root,"actual plugin details") { texts(root).any { it.contains("引擎设置 (") } }
            screenshot(root,"actual-plugin-settings-$engine")
        } finally { state.value = previous; owner.pause().stop().destroy() }
    }

    @Test fun materialActualSpeakers() = speakers(UiDesignEngine.MATERIAL_EXPRESSIVE, false)
    @Test fun miuixActualSpeakers() = speakers(UiDesignEngine.MIUIX, true)
    @Test fun materialActualSpeakersDark() = speakers(UiDesignEngine.MATERIAL_EXPRESSIVE, true)
    @Test fun miuixActualSpeakersLight() = speakers(UiDesignEngine.MIUIX, false)
    private fun speakers(engine: UiDesignEngine, dark: Boolean) {
        theme(engine, dark)
        val owner = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = owner.get()
        val host = ComposeView(activity)
        val root = FrameLayout(activity).apply { addView(host, ViewGroup.LayoutParams(-1,-1)) }
        activity.setContentView(root)
        val catalog = listOf("MiMo 默认", "冰糖 · 女声", "茉莉 · 女声", "苏打 · 男声").mapIndexed { i,n ->
            TtsVoicePackSpeaker("fixture:$i", "fixture_visual", "voice$i", n, groupName = "内置音色")
        }
        // Fixture-only provider intentionally cannot synthesize. The actual production page
        // can now show its real enabled preview controls without any network/audio action.
        val provider = object : TtsEngineProvider {
            override val descriptor = TtsEngineDescriptor(engineCode = "fixture_visual", displayName = "本地UI测试", mode = TtsEngineMode.ONLINE)
            override fun synthesize(request: TtsSynthesisRequest, cancellation: TtsCancellationSignal): TtsAudioData =
                error("No real synthesis in a visual fixture")
        }
        fun field(name: String) = TtsPluginManager.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(TtsPluginManager)
        @Suppress("UNCHECKED_CAST") val providers = field("providerMap") as MutableMap<String, TtsEngineProvider>
        @Suppress("UNCHECKED_CAST") val owners = field("providerOwnerPackageMap") as MutableMap<String, String>
        val oldProvider = providers.put("fixture_visual", provider)
        val oldOwner = owners.put("fixture_visual", "test.visual.plugin")
        try {
            host.setContent { LegadoComposeTheme {
                TtsVoicePackSpeakersDialog(TtsVoicePackEngine("fixture_visual", name = "小米 MiMo 语音"),
                    catalog, onDismiss = {}, fullPage = true)
            } }
            await(root, "full real speaker page") { texts(root).contains("发言人管理") && texts(root).contains(catalog.first().name) }
            screenshot(root, "actual-speaker-page-$engine")
            assertTrue(texts(root).contains("小米 MiMo 语音"))
        } finally {
            host.disposeComposition()
            if (oldProvider == null) providers.remove("fixture_visual") else providers["fixture_visual"] = oldProvider
            if (oldOwner == null) owners.remove("fixture_visual") else owners["fixture_visual"] = oldOwner
            owner.pause().stop().destroy()
        }
    }

    @Test fun materialActualShelfList() = shelf(UiDesignEngine.MATERIAL_EXPRESSIVE, false, 0)
    @Test fun miuixActualShelfGrid() = shelf(UiDesignEngine.MIUIX, true, 3)
    private fun shelf(engine: UiDesignEngine, dark: Boolean, layout: Int) {
        theme(engine, dark)
        AppConfig.bookshelfLayout = layout
        AppConfig.bookshelfListIntroLines = 2
        AppConfig.showBookname = 0
        // Room I/O runs on a separate thread, only inside the fresh test app sandbox.
        val task = java.util.concurrent.FutureTask {
            appDb.bookGroupDao.insert(BookGroup(BookGroup.IdAll, "全部"))
            val rows = (1..6).map { i ->
                Book(bookUrl = "file:///fixture-book-$i.txt", name = "视觉测试书籍 $i", author = "作者 $i",
                    intro = "这是一个用于验证书架真实布局的示例。这里保留书籍简介的自定义显示行数。",
                    latestChapterTitle = "第432章 后续！", durChapterTitle = "第254章 乾坤境",
                    totalChapterNum = 432, durChapterIndex = 253)
            }.toTypedArray()
            appDb.bookDao.insertRaw(*rows)
        }
        Thread(task).start(); task.get(20, java.util.concurrent.TimeUnit.SECONDS)
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).create()
        val activity = owner.get()
        activity.setTheme(if (dark) R.style.AppTheme_Dark else R.style.AppTheme_Light)
        owner.start().resume().visible()
        try {
            val root = FrameLayout(activity).apply { id = View.generateViewId() }
            activity.setContentView(root)
            activity.supportFragmentManager.beginTransaction().add(root.id, BookshelfFragment1()).commitNow()
            await(root,"actual shelf records") { texts(root).any { it.startsWith("视觉测试书籍") } }
            screenshot(root, "actual-shelf-layout$layout-$engine")
        } finally { owner.pause().stop().destroy() }
    }
    @Test fun shelfDefaultMarginOnlyAndPersistedLayout() {
        val prefs = app.defaultSharedPreferences
        prefs.edit().remove(PreferKey.bookshelfMargin).commit()
        assertEquals(AppConfig.defaultBookshelfMarginPx(app.resources.displayMetrics.density), AppConfig.bookshelfMargin)
        assertEquals(5, AppConfig.defaultBookshelfMarginPx(1f))
        assertEquals(12, AppConfig.defaultBookshelfMarginPx(2.4f))
        assertEquals(5f, AppConfig.defaultBookshelfMarginPx(2.4f) / 2.4f, .001f)
        AppConfig.bookshelfMargin = 12
        assertEquals(12, AppConfig.bookshelfMargin)
        AppConfig.bookshelfMargin = 0
        assertEquals(0, AppConfig.bookshelfMargin)
        listOf(0, 1, 3, 4).forEach { layout ->
            AppConfig.bookshelfLayout = layout
            assertEquals(layout, AppConfig.bookshelfLayout)
        }
    }
    @Test fun materialFullShelfHost() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"bookshelf",0)
    @Test fun miuixFullShelfHost() = fullMainShell(UiDesignEngine.MIUIX,true,"bookshelf",3)
    @Test fun materialFullShelfFourColumns() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"bookshelf",4)
    @Test fun materialFullMyHost() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"my",0)
    @Test fun miuixFullMyHost() = fullMainShell(UiDesignEngine.MIUIX,true,"my",0)
    @Test fun materialFullShelfGrid() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,false,"bookshelf",3)
    @Test fun miuixFullShelfList() = fullMainShell(UiDesignEngine.MIUIX,true,"bookshelf",0)
    @Test fun materialFullShelfListDark() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,true,"bookshelf",0)
    @Test fun materialFullShelfGridDark() = fullMainShell(UiDesignEngine.MATERIAL_EXPRESSIVE,true,"bookshelf",3)
    @Test fun miuixFullShelfListLight() = fullMainShell(UiDesignEngine.MIUIX,false,"bookshelf",0)
    @Test fun miuixFullShelfGridLight() = fullMainShell(UiDesignEngine.MIUIX,false,"bookshelf",3)
    private fun fullMainShell(engine: UiDesignEngine, dark: Boolean, home: String, layout: Int) {
        // Run the expensive real main-shell test only in an explicit separate process,
        // bounded by the external native runner (not with a shared-JVM fixture suite).
        assumeTrue("Requires an isolated Main shell native runner", System.getProperty("native.qa.mainShell.enabled") == "true")
        theme(engine, dark)
        app.defaultSharedPreferences.edit().putString(PreferKey.defaultHomePage, home).commit()
        AppConfig.bookGroupStyle = 0
        AppConfig.bookshelfLayout = layout
        AppConfig.bookshelfListIntroLines = 2
        AppConfig.showBookname = 0
        // Create only local fixture records under the fresh Robolectric Application sandbox.
        val task = java.util.concurrent.FutureTask {
            appDb.bookGroupDao.insert(BookGroup(BookGroup.IdAll, "全部"))
            appDb.bookDao.insertRaw(*(1..6).map { i -> Book(bookUrl = "file:///fixture-main-$i.txt",
                name = "视觉测试书籍 $i", author = "作者 $i", intro = "仅视觉测试，保留自定义简介行数。",
                latestChapterTitle = "第432章 后续！", durChapterTitle = "第254章 乾坤镜", totalChapterNum = 432,
                durChapterIndex = 253) }.toTypedArray())
        }
        Thread(task).start(); task.get(20, java.util.concurrent.TimeUnit.SECONDS)
        // Deliberately skip postCreate: startup update/backup/network workflows are not part
        // of this page-visual fixture. Actual onCreate, activities/fragments and layout still run.
        val owner = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        try {
            val root = owner.get().findViewById<ViewGroup>(android.R.id.content)
            await(root, "actual Main page: $home") {
                if (home == "my") nodes(root).any { it.config.getOrNull(SemanticsProperties.TestTag) == "my-row:bookSourceManage" }
                else texts(root).any { it.startsWith("视觉测试书籍") }
            }
            screenshot(root,"actual-main-$home-$engine-$layout")
        } finally { owner.pause().stop().destroy() }
    }

}
