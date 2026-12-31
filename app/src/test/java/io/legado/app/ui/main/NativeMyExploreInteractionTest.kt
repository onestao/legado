package io.legado.app.ui.main

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.fragment.app.FragmentActivity
import io.legado.app.R
import io.legado.app.ui.config.AppearanceSettingsRoutes
import io.legado.app.ui.config.AppearanceSection
import io.legado.app.ui.config.appearanceHeaderKeys
import io.legado.app.ui.config.AppearanceThemeEditorGroup
import io.legado.app.ui.config.AppearanceKitActivity
import io.legado.app.ui.config.ThemeConfigFragment
import io.legado.app.ui.config.ThemeManageActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.compose.SettingChoiceSpec
import io.legado.app.ui.config.compose.SettingActionSpec
import io.legado.app.ui.config.compose.SettingSwitchSpec
import io.legado.app.ui.config.compose.compactSettingEntries
import io.legado.app.ui.config.compose.findSettingTargetIndex
import io.legado.app.ui.config.compose.dispatchSettingSearchTarget
import org.xmlpull.v1.XmlPullParser
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.WindowRecomposerFactory
import androidx.compose.ui.platform.WindowRecomposerPolicy
import androidx.compose.ui.platform.createLifecycleAwareWindowRecomposer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.legado.app.constant.PreferKey
import io.legado.app.constant.EventBus
import io.legado.app.utils.eventObservable
import androidx.lifecycle.Observer
import io.legado.app.service.BaseReadAloudService
import io.legado.app.databinding.ItemFindBookBinding
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.ui.main.explore.bindClassicSourceCard
import io.legado.app.ui.main.my.*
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
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMyExploreInteractionTest {
    @Before fun nativeOnly() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }
    @Test fun materialRealGroupedRows() = verifyMy(UiDesignEngine.MATERIAL_EXPRESSIVE,false)
    @Test fun miuixRealGroupedRowsDark() = verifyMy(UiDesignEngine.MIUIX,true)
    @Test fun materialCompact360() = verifyMy(UiDesignEngine.MATERIAL_EXPRESSIVE,false,360)
    @Test fun miuixCompact360() = verifyMy(UiDesignEngine.MIUIX,true,360)
    @Test fun materialCompactNarrowLargeText() = verifyMy(UiDesignEngine.MATERIAL_EXPRESSIVE,false,280,1.4f)
    @Test fun miuixCompactNarrowLargeText() = verifyMy(UiDesignEngine.MIUIX,true,280,1.4f)

    private fun verifyMy(engine:UiDesignEngine, night:Boolean, width:Int=420, fontScale:Float=1f) {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get()
        val oldMode=AppConfig.themeMode; val oldInk=AppConfig.isEInkMode
        val prefs=activity.defaultSharedPreferences
        val keys=UiDesignPreferences.keys+PreferKey.themeMode
        val saved=prefs.all.filterKeys {it in keys}
        val host=ComposeView(activity); val root=FrameLayout(activity)
        root.addView(host,FrameLayout.LayoutParams(width,720)); activity.setContentView(root)
        val calls=mutableListOf<String>()
        val query=mutableStateOf("")
        val presentation=MyPagePresentation("")
        var appliedQuery: String? = null
        val web=mutableStateOf(MyWebServiceUiState(false,"Off"))
        val drawBitmap = Bitmap.createBitmap(width, 720, Bitmap.Config.ARGB_8888)
        val runtime = NativeChromeRuntimeClock(activity, host)
        val sections=listOf(
            MySettingsSectionModel("Rules", listOf(MySettingsRowModel("bookSourceManage","Sources"),MySettingsRowModel("dictRuleManage","Dictionary","Configure dictionary rules"))),
            MySettingsSectionModel("Services",listOf(MySettingsRowModel("webService","Web","",MySettingsRowKind.WebService))),
            MySettingsSectionModel("Additional", listOf(MySettingsRowModel("rssSourceManage","RSS source"), MySettingsRowModel("ai_setting","AI options"))),
        )
        val search=listOf(MySettingsSubSearchItem("bookSourceManage","Unique nested result","","target","owner"))
        try {
            val mode=if(night) "2" else "1"
            prefs.edit().putString(PreferKey.themeMode,mode).commit()
            AppConfig.themeMode=mode; AppConfig.isEInkMode=false
            UiDesignPreferences.write(activity,UiDesignPreferences.read(activity).copy(engine=engine,
                colorMode=UiDesignColorMode.SEED,seedArgb=0xff6750a4.toInt(),glass=false,uiFontScale=if(fontScale==1f) 0 else (fontScale*10).toInt()))
            runtime.setContent { LegadoComposeTheme {
                val currentQuery = query.value
                SideEffect { appliedQuery = currentQuery }
                MySettingsScreen(sections,search,currentQuery,"Light",presentation,true,1L,web.value,MyWebServiceUiState(false,"Off"),
                    {},{calls+="switch";web.value=web.value.copy(checked=it)},{calls+="details"},
                    {},{}, {key,target->calls+="$key:${target?.key ?: ""}"})
            }}
            fun pump() {
                runtime.advanceFrame()
                root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(720,View.MeasureSpec.EXACTLY));root.layout(0,0,width,720)
                root.draw(Canvas(drawBitmap))
                Snapshot.sendApplyNotifications()
            }
            fun settle() { repeat(12) { pump() } }
            fun awaitRendered(label: String, condition: () -> Boolean) {
                repeat(120) {
                    pump()
                    if (condition()) return
                }
                fail("Missing real My UI $label; requested=${query.value}, applied=$appliedQuery " +
                    "runtime=${runtime.diagnostic()} tags=" +
                    checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
                        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) })
            }
            fun nodeTag(tag:String)=checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
                .firstOrNull{it.config.getOrNull(SemanticsProperties.TestTag)==tag}
            fun click(tag:String) {
                val node=checkNotNull(nodeTag(tag)){"Missing real node $tag"}
                assertTrue(node.boundsInRoot.width>0f)
                val action=checkNotNull(node.config.getOrNull(SemanticsActions.OnClick)?.action)
                assertTrue(action())
                settle()
            }
            settle()
            runtime.verifySentinel(::pump)
            assertNotNull(nodeTag("my-section:0")); assertNotNull(nodeTag("my-section:1"))
            val density=activity.resources.displayMetrics.density
            val source=checkNotNull(nodeTag("my-row:bookSourceManage")).boundsInRoot
            val dict=checkNotNull(nodeTag("my-row:dictRuleManage")).boundsInRoot
            val webBounds=checkNotNull(nodeTag("my-row:webService")).boundsInRoot
            val section0=checkNotNull(nodeTag("my-section:0")).boundsInRoot
            val section1=checkNotNull(nodeTag("my-section:1")).boundsInRoot
            println("actual My bounds engine=$engine width=$width scale=$fontScale source=${source.height/density}dp dict=${dict.height/density}dp web=${webBounds.height/density}dp gap=${(section1.top-section0.bottom)/density}dp")
            assertTrue(source.height/density >= 47f)
            assertTrue(dict.height/density >= 47f)
            if (fontScale==1f) {
                assertTrue("ordinary single-line row should not be an oversized 72dp two-line tile",dict.height/density <= 64f)
                assertTrue("full size web control",webBounds.height/density >= 47f)
            }
            assertTrue("rows must not overlap",source.bottom <= dict.top + 1)
            val original=buildVisibleSections(sections,search,"",web.value,MyWebServiceUiState(false,"Off"),"Light")
            assertEquals("",original.first().rows[1].displaySummary(""))
            val indexed=buildVisibleSections(sections,search,"Configure dictionary",web.value,MyWebServiceUiState(false,"Off"),"Light")
            assertEquals("Configure dictionary rules",indexed.single().rows.single().displaySummary("Configure dictionary"))
            frame(root,"my-${engine.name}-${if(night) "dark" else "light"}-${width}-${fontScale}")
            click("my-row:bookSourceManage"); click("my-row:webService"); click("my-switch:webService")
            assertEquals(listOf("bookSourceManage:","details","switch"),calls)
            assertTrue(web.value.checked)
            fun changeQuery(next: String, expectedTag: String, absentTag: String?) {
                assertTrue(presentation.changeQuery(next))
                query.value = next
                // First require a committed recomposition of the requested query,
                // then observe the real lazy layout/semantics, not a model-only result.
                awaitRendered("query commit $next") { appliedQuery == next }
                awaitRendered("query layout $next") {
                    nodeTag(expectedTag)?.boundsInRoot?.width?.let { it > 0f } == true &&
                        (absentTag == null || nodeTag(absentTag) == null)
                }
                if (absentTag != null) assertNull(nodeTag(absentTag))
            }
            val matching = buildVisibleSections(sections,search,"Unique nested result",web.value,MyWebServiceUiState(false,"Off"),"Light")
            assertEquals(listOf("bookSourceManage"), matching.flatMap { it.rows }.map { it.row.key })
            changeQuery("Unique nested result", "my-row:bookSourceManage", "my-row:webService")
            assertNull(nodeTag("my-row:webService"))
            click("my-row:bookSourceManage")
            assertEquals("bookSourceManage:target",calls.last())
            changeQuery("", "my-row:webService", null)
            assertNotNull(nodeTag("my-row:webService"))
            changeQuery("RSS source", "my-row:rssSourceManage", "my-row:webService")
            assertTrue(checkNotNull(nodeTag("my-row:rssSourceManage")).boundsInRoot.width > 0f)
            frame(root,"my-rss-${engine.name}")
            changeQuery("AI options", "my-row:ai_setting", "my-row:rssSourceManage")
            assertTrue(checkNotNull(nodeTag("my-row:ai_setting")).boundsInRoot.width > 0f)
            frame(root,"my-ai-${engine.name}")
        } finally {
            drawBitmap.recycle(); runtime.close();owner.pause().stop().destroy()
            AppConfig.themeMode=oldMode;AppConfig.isEInkMode=oldInk
            prefs.edit().also { e -> keys.forEach {e.remove(it)}
                saved.forEach{(k,v)->when(v){
                    is String->e.putString(k,v);is Int->e.putInt(k,v);is Boolean->e.putBoolean(k,v)
                    is Long->e.putLong(k,v);is Float->e.putFloat(k,v);is Set<*>->e.putStringSet(k,v.filterIsInstance<String>().toSet())
                    else->Unit
                }}
            }.commit()
        }
    }
    @Test fun materialUnifiedAppearancePageAndRoutes() = verifyUnifiedAppearance(UiDesignEngine.MATERIAL_EXPRESSIVE)
    @Test fun miuixUnifiedAppearancePageAndRoutes() = verifyUnifiedAppearance(UiDesignEngine.MIUIX)

    private fun verifyUnifiedAppearance(engine: UiDesignEngine) {
        val owner = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        val activity = owner.get()
        val oldInk = AppConfig.isEInkMode
        val prefs = activity.defaultSharedPreferences
        val settingsKeys = UiDesignPreferences.keys + PreferKey.themeMode +
            AppearanceSettingsRoutes.movedFromOther
        val saved = prefs.all.filterKeys { it in settingsKeys }
        val root = FrameLayout(activity).apply { id = View.generateViewId() }
        activity.setContentView(root)
        val fragment = ThemeConfigFragment()
        val drawBitmap = Bitmap.createBitmap(420, 820, Bitmap.Config.ARGB_8888)
        val runtime = AppearanceWindowRuntimeClock()
        try {
            runtime.withActualWindowFactory {
            AppConfig.isEInkMode = false
            prefs.edit().putString(PreferKey.themeMode, "1").commit()
            UiDesignPreferences.write(activity, UiDesignPreferences.read(activity).copy(engine = engine,
                colorMode = UiDesignColorMode.SEED, glass = false))
            activity.supportFragmentManager.beginTransaction().add(root.id, fragment).commitNow()
            val page = fragment.appearancePageSpec()
            val items = page.sections.flatMap { it.items }
            val keys = items.map { it.key }
            assertEquals(R.string.appearance_settings, page.titleRes)
            assertEquals("six user-facing domains", 6, page.sections.size)
            assertEquals("no duplicated controls", keys.toSet().size, keys.size)
            assertTrue(keys.containsAll(UiDesignPreferences.keys + PreferKey.themeMode +
                AppearanceSettingsRoutes.movedFromOther +
                setOf("theme_manage", AppearanceSettingsRoutes.KIT_MANAGE,
                    "navigation_bar_manage", "top_bar_manage", "book_info_manage",
                    "bubble_manage", "epub_loading_templates",
                    "discoverySubscriptionSettings", "share_note_template_manage", ConfigTag.COVER_CONFIG,
                    ConfigTag.WELCOME_CONFIG, PreferKey.launcherIcon, PreferKey.mainTransparentStatusBar,
                    PreferKey.immersiveManageBar)))
            assertFalse("capsule belongs to read-aloud settings", keys.contains(AppearanceSettingsRoutes.LEGACY_CAPSULE_KEY))
            val overview = fragment.destinationPageSpec(null).sections.flatMap { it.items }
            assertEquals(AppearanceSettingsRoutes.quickKeys, overview.take(3).map { it.key }.toSet())
            val destinations = overview.drop(3)
            assertEquals(AppearanceSection.entries.map { it.routeKey }, destinations.map { it.key })
            val categoryItems = AppearanceSection.entries.flatMap {
                fragment.destinationPageSpec(it).sections.flatMap { section -> section.items }
            }
            val realCategoryKeys = categoryItems.map { it.key }.filterNot { it == "appearance_reader_audio_link" }
            assertEquals(keys.toSet() - AppearanceSettingsRoutes.quickKeys, realCategoryKeys.toSet())
            assertEquals("no duplicate preference across overview and sections", realCategoryKeys.size, realCategoryKeys.toSet().size)
            assertTrue(UiDesignPreferences.READER_GLASS_OPACITY in realCategoryKeys)
            assertTrue(UiDesignPreferences.GLASS_BLUR in realCategoryKeys)
            fun pumpAppearance() {
                runtime.advanceFrame()
                activity.supportFragmentManager.executePendingTransactions()
                root.measure(View.MeasureSpec.makeMeasureSpec(420, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 420, 820)
                root.draw(Canvas(drawBitmap))
                Snapshot.sendApplyNotifications()
            }
            fun appearanceNodes(merged: Boolean = true) =
                findRoot(fragment.requireView())?.semanticsOwner?.getAllSemanticsNodes(merged).orEmpty()
            fun action(label: String) = appearanceNodes().firstOrNull { node ->
                node.boundsInRoot.height > 0f &&
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } &&
                    node.config.getOrNull(SemanticsActions.OnClick)?.action != null
            }
            fun awaitAppearance(label: String, condition: () -> Boolean) {
                repeat(180) {
                    pumpAppearance()
                    if (condition()) return
                }
                fail("Missing actual appearance $label; activity title=${activity.title}, " +
                    "fragment=${fragment.lifecycle.currentState}, viewLifecycle=${fragment.viewLifecycleOwner.lifecycle.currentState}, " +
                    "runtime=${runtime.diagnostic()}, " +
                    "texts=${appearanceNodes(false).flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }}")
            }
            val overviewPage = fragment.destinationPageSpec(null)
            val headerKeys = appearanceHeaderKeys(overviewPage, engine, false)
            val bodyEntries = compactSettingEntries(overviewPage.copy(sections = overviewPage.sections.map {
                it.copy(items = it.items.filterNot { item -> item.key in headerKeys })
            }))
            fun scrollAppearance(index: Int) {
                val scroll = appearanceNodes().firstOrNull { it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action != null }
                    ?: error("Missing actual appearance scroll action")
                assertTrue(checkNotNull(scroll.config.getOrNull(SemanticsActions.ScrollToIndex)?.action)(index))
            }
            val overviewTitle = activity.getString(R.string.appearance_settings)
            awaitAppearance("overview ready") { activity.title.toString() == overviewTitle &&
                appearanceNodes().any { it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action != null } }
            runtime.requireInstalled(fragment.requireView())
            destinations.zip(AppearanceSection.entries).forEach { (item, expected) ->
                assertTrue(item is SettingActionSpec)
                val label = item.title.toString()
                if (action(label) == null) {
                    val index = findSettingTargetIndex(bodyEntries, item.key)
                    assertTrue("Category is in actual overview body", index >= 0)
                    scrollAppearance(index + if (headerKeys.isNotEmpty()) 1 else 0)
                }
                awaitAppearance("category $label") { action(label) != null }
                val beforePush = runtime.marker()
                assertTrue(checkNotNull(action(label)?.config?.getOrNull(SemanticsActions.OnClick)?.action)())
                val sectionTitle = activity.getString(expected.titleRes)
                awaitAppearance("actual section $sectionTitle") {
                    activity.title.toString() == sectionTitle &&
                        appearanceNodes().any { node ->
                            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == sectionTitle }
                        } && appearanceNodes().any {
                            it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action != null
                        }
                }
                runtime.requireProgress(beforePush, "actual push $sectionTitle")
                assertSame(fragment, activity.supportFragmentManager.findFragmentById(root.id))
                assertNull("Category navigation must stay in the same activity", shadowOf(activity).nextStartedActivity)
                // The current entry's actual active semantics owner is ready.
                // NavDisplay owns a committed stack pop.
                val beforePop = runtime.marker()
                activity.onBackPressedDispatcher.onBackPressed()
                awaitAppearance("overview after Back") {
                    activity.title.toString() == overviewTitle &&
                        appearanceNodes().any { it.config.getOrNull(SemanticsActions.ScrollToIndex)?.action != null }
                }
                runtime.requireProgress(beforePop, "actual back from $sectionTitle")
                assertFalse(activity.isFinishing)
                assertNull("Returning to overview must not launch another activity", shadowOf(activity).nextStartedActivity)
            }
            scrollAppearance(0)
            awaitAppearance("overview header restored") {
                appearanceNodes(false).any { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-palette-preview" }
            }
            assertTrue(audioManagementMyRow(activity).searchAliases.contains("胶囊"))
            val section = appearanceMySection(activity)
            assertEquals(listOf(AppearanceSettingsRoutes.OVERVIEW_KEY, "ai_setting"), section.rows.map { it.key })
            fun xmlRows(resId: Int): List<MySettingsSubSearchItem> {
                val result = mutableListOf<MySettingsSubSearchItem>()
                val parser = activity.resources.getXml(resId)
                try {
                    while (parser.eventType != XmlPullParser.END_DOCUMENT) {
                        if (parser.eventType == XmlPullParser.START_TAG) {
                            val ns = "http://schemas.android.com/apk/res/android"
                            val key = parser.getAttributeValue(ns, "key")
                            val titleRes = parser.getAttributeResourceValue(ns, "title", 0)
                            if (!key.isNullOrBlank() && titleRes != 0) {
                                result += MySettingsSubSearchItem(AppearanceSettingsRoutes.OVERVIEW_KEY,
                                    activity.getString(titleRes), "", key, ConfigTag.THEME_CONFIG)
                            }
                        }
                        parser.next()
                    }
                } finally { parser.close() }
                return result
            }
            val search = xmlRows(R.xml.pref_config_theme)
            val entries = compactSettingEntries(page)
            assertEquals(search.map { it.key }.toSet().size, search.size)
            search.forEach { target ->
                val destination = AppearanceSection.entries.firstOrNull { it.routeKey == target.key }
                if (destination != null) {
                    assertEquals(destination, AppearanceSettingsRoutes.sectionForTarget(target.key))
                    assertTrue(fragment.destinationPageSpec(destination).sections.any { it.items.isNotEmpty() })
                } else assertTrue("missing search target ${target.key}", findSettingTargetIndex(entries, target.key) >= 0)
            }
            assertTrue(xmlRows(R.xml.pref_config_other).none { it.key in AppearanceSettingsRoutes.movedFromOther })
            assertEquals(1, xmlRows(R.xml.pref_main).count { it.key == AppearanceSettingsRoutes.OVERVIEW_KEY })
            assertTrue(xmlRows(R.xml.pref_main).none { it.key in listOf(PreferKey.themeMode, AppearanceSettingsRoutes.KIT_MANAGE) })
            val searchResults = buildVisibleSections(listOf(section), search, "themeMode",
                MyWebServiceUiState(false, ""), MyWebServiceUiState(false, ""), "")
            assertEquals(PreferKey.themeMode, searchResults.single().rows.single().searchTarget?.key)
            val size = items.single { it.key == UiDesignPreferences.FONT_SCALE } as SettingChoiceSpec
            assertEquals(listOf("0","-1")+(8..16).map { it.toString() },size.options.map { it.value })
            val runningField = BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible = true }
            val oldRunning = runningField.getBoolean(null)
            var fontRecreateEvents = 0
            val recreateObservable = eventObservable<String>(EventBus.RECREATE)
            val recreateObserver = Observer<String> { fontRecreateEvents++ }
            recreateObservable.observeForever(recreateObserver)
            try {
                runningField.setBoolean(null, true)
                size.onSelected("9")
                assertEquals(9,UiDesignPreferences.read(activity).uiFontScale)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                assertEquals("Font selection must not recreate hosts during playback",0,fontRecreateEvents)
                runningField.setBoolean(null, false)
                size.onSelected("12")
                size.onSelected("0")
                assertEquals(0,UiDesignPreferences.read(activity).uiFontScale)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
                assertEquals("Font preview/reset do not dispatch a global recreate",0,fontRecreateEvents)
            } finally {
                runningField.setBoolean(null, oldRunning)
                recreateObservable.removeObserver(recreateObserver)
            }
            val mode = items.single { it.key == PreferKey.themeMode } as SettingChoiceSpec
            assertEquals(listOf("0", "1", "2", "3"), mode.options.map { it.value })
            val home = items.single { it.key == PreferKey.defaultHomePage } as SettingChoiceSpec
            val alternateHome = home.options.first { it.value != home.selectedValue }.value
            home.onSelected(alternateHome)
            assertEquals(alternateHome, prefs.getString(PreferKey.defaultHomePage, null))
            val highRefresh = items.single { it.key == PreferKey.highBrush } as SettingSwitchSpec
            assertFalse(dispatchSettingSearchTarget(highRefresh, true) { fail("Search must not toggle a setting") })
            val oldTarget = findSettingTargetIndex(entries, PreferKey.fontScale)
            assertEquals(AppearanceSettingsRoutes.FONT_EDITOR, entries[oldTarget].setting?.key)
            fun launch(key: String) = (items.single { it.key == key } as SettingActionSpec).let { item ->
                assertTrue(dispatchSettingSearchTarget(item, true) { (it as SettingActionSpec).onClick() })
                checkNotNull(shadowOf(activity).nextStartedActivity)
            }
            launch(AppearanceSettingsRoutes.KIT_MANAGE).let {
                assertEquals(AppearanceKitActivity::class.java.name, it.component?.className)
            }
            mapOf(
                AppearanceSettingsRoutes.COLOR_EDITOR to AppearanceThemeEditorGroup.COLOR,
                AppearanceSettingsRoutes.FONT_EDITOR to AppearanceThemeEditorGroup.FONT,
                AppearanceSettingsRoutes.BACKGROUND_EDITOR to AppearanceThemeEditorGroup.IMAGE,
                AppearanceSettingsRoutes.SURFACE_EDITOR to AppearanceThemeEditorGroup.INTERFACE
            ).forEach { (key, group) ->
                launch(key).let {
                    assertEquals(ThemeManageActivity::class.java.name, it.component?.className)
                    assertEquals(group.name, it.getStringExtra(AppearanceSettingsRoutes.EDITOR_GROUP_EXTRA))
                }
            }
            // Render the actual attached ThemeConfigFragment via its real Compose host,
            // not a generated model screenshot. Test only the JVM/native renderer, not Android 16.
            repeat(14) { pumpAppearance() }
            val texts = checkNotNull(findRoot(fragment.requireView())).semanticsOwner.getAllSemanticsNodes(true)
                .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                .map { it.text }
            assertTrue("theme style control must be rendered", texts.contains(activity.getString(R.string.ui_design_engine)))
            val headerNodes = checkNotNull(findRoot(fragment.requireView())).semanticsOwner.getAllSemanticsNodes(true)
            if (engine == UiDesignEngine.MATERIAL_EXPRESSIVE) {
                assertTrue("real M3 mode selector and palette preview must render",
                    headerNodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-mode-segments" } &&
                    headerNodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-palette-preview" })
                val seed = headerNodes.single { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-color:SEED" }
                assertTrue("palette control maintains 48dp target", seed.boundsInRoot.height >= 48f)
                val existing = headerNodes.single { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-color:EXISTING" }
                assertTrue(checkNotNull(existing.config.getOrNull(SemanticsActions.OnClick)?.action)())
                assertEquals(UiDesignColorMode.EXISTING, UiDesignPreferences.read(activity).colorMode)
            } else {
                assertTrue("native Miuix mode row has its true choice value", texts.contains(activity.getString(R.string.theme_mode)))
                assertEquals(1, headerNodes.count { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-head:" + UiDesignPreferences.COLOR_MODE })
                assertFalse(headerNodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-dynamic-switch" })
                assertTrue(headerNodes.any { it.config.getOrNull(SemanticsProperties.TestTag) == "appearance-palette-preview" })
            }
            frame(root, "appearance-${engine.name}-top")
            }
        } finally {
            drawBitmap.recycle()
            (fragment.view as? ComposeView)?.disposeComposition()
            runtime.close()
            owner.pause().stop().destroy()
            AppConfig.isEInkMode = oldInk
            prefs.edit().also { edit ->
                settingsKeys.forEach { edit.remove(it) }
                saved.forEach { (key, value) ->
                    when (value) {
                        is String -> edit.putString(key, value)
                        is Int -> edit.putInt(key, value)
                        is Boolean -> edit.putBoolean(key, value)
                        else -> Unit
                    }
                }
            }.commit()
        }
    }

    /** Same frame input as the proven NativeChromeRuntimeClock, but installed
     * through the real window factory before ThemeConfigFragment creates its
     * own ComposeView. Its actual Nav3 entry lifecycle and content are untouched. */
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    private class AppearanceWindowRuntimeClock : AutoCloseable {
        private val clock = BroadcastFrameClock()
        private var recomposer: Recomposer? = null
        private var factoryView: View? = null
        private var ownerLifecycle: Lifecycle? = null
        private var deliveredFrames = 0
        private var frameCount = 0
        private var lastFrameNanos = Long.MIN_VALUE

        fun withActualWindowFactory(block: () -> Unit) {
            val factory = WindowRecomposerFactory { view ->
                check(recomposer == null) { "Appearance unexpectedly created a second window recomposer" }
                factoryView = view
                ownerLifecycle = view.findViewTreeLifecycleOwner()?.lifecycle
                // Keep the Compose factory's real ViewTree lifecycle inference;
                // inject only the monotonic frame input for the native JVM host.
                view.createLifecycleAwareWindowRecomposer(Dispatchers.Main.immediate + clock)
                    .also { recomposer = it }
            }
            WindowRecomposerPolicy.withFactory(factory, block)
        }

        fun advanceFrame() {
            val looper = shadowOf(Looper.getMainLooper())
            Snapshot.sendApplyNotifications()
            looper.idleFor(Duration.ofMillis(16))
            Snapshot.sendApplyNotifications()
            looper.idle()
            val time = SystemClock.uptimeMillis() * 1_000_000L
            check(time > lastFrameNanos) { "Non-monotonic appearance QA frame: $time <= $lastFrameNanos" }
            lastFrameNanos = time
            frameCount++
            if (clock.hasAwaiters) deliveredFrames++
            clock.sendFrame(time)
            looper.idle()
        }

        fun requireInstalled(actualFragmentView: View) {
            assertNotNull("Real window factory was not called: ${diagnostic()}", recomposer)
            assertTrue("Actual fragment and window recomposer must share the attached window: ${diagnostic()}",
                actualFragmentView.isAttachedToWindow && actualFragmentView.windowToken != null &&
                    actualFragmentView.windowToken == factoryView?.windowToken)
            assertTrue("Actual window lifecycle not resumed: ${diagnostic()}",
                ownerLifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) == true)
            assertTrue("Actual window recomposer inactive: ${diagnostic()}",
                recomposer?.currentState?.value in setOf(Recomposer.State.Idle, Recomposer.State.PendingWork))
        }

        fun marker(): Pair<Long, Int> = checkNotNull(recomposer).changeCount to deliveredFrames
        fun requireProgress(before: Pair<Long, Int>, action: String) {
            val now = marker()
            assertTrue("$action did not commit through the actual window clock: before=$before now=$now ${diagnostic()}",
                now.first > before.first && now.second > before.second)
        }

        fun diagnostic(): String =
            "owner=${ownerLifecycle?.currentState}, recomposer=${recomposer?.currentState?.value}, " +
                "changes=${recomposer?.changeCount}, frames=$frameCount, delivered=$deliveredFrames, " +
                "waiters=${clock.hasAwaiters}, attached=${factoryView?.isAttachedToWindow}"

        override fun close() {
            recomposer?.cancel()
            clock.cancel()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun realClassicSourceBindingResetsRecycledArrow() {
        val owner=Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity=owner.get(); val oldInk=AppConfig.isEInkMode
        try {
            AppConfig.isEInkMode=true // deterministic native immediate rendering
            val binding=ItemFindBookBinding.inflate(activity.layoutInflater)
            activity.setContentView(binding.root)
            binding.root.setPadding(16,10,16,0)
            binding.tvName.text="Source A"
            bindClassicSourceCard(binding,activity,"A",false)
            assertEquals(0f,binding.ivStatus.rotation,0f)
            val first=binding.root.background
            bindClassicSourceCard(binding,activity,"A",true)
            assertEquals(90f,binding.ivStatus.rotation,0f)
            assertNotSame(first,binding.root.background)
            assertEquals(16,binding.root.paddingLeft)
            binding.root.measure(View.MeasureSpec.makeMeasureSpec(420,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(240,View.MeasureSpec.EXACTLY))
            binding.root.layout(0,0,420,240)
            frame(binding.root,"classic-source-expanded")
            bindClassicSourceCard(binding,activity,"B",false)
            assertEquals(0f,binding.ivStatus.rotation,0f)
            assertEquals("B",binding.ivStatus.tag)
            assertEquals(10,binding.root.paddingTop)
        } finally {AppConfig.isEInkMode=oldInk;owner.pause().stop().destroy()}
    }
    private fun findRoot(v:View):ViewRootForTest? {
        if(v is ViewRootForTest)return v
        if(v is ViewGroup)for(i in 0 until v.childCount)findRoot(v.getChildAt(i))?.let{return it}
        return null
    }
    private fun frame(view:View,name:String){
        val out=System.getProperty("native.qa.preview.dir")?.let(::File)?:return
        out.mkdirs()
        val bmp=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888)
        try {view.draw(Canvas(bmp));File(out,"$name.png").outputStream().use{assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it))}}
        finally{bmp.recycle()}
    }
}
