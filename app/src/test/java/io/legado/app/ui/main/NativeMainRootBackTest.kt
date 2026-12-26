package io.legado.app.ui.main

import android.animation.ValueAnimator
import android.app.Application
import android.content.Intent
import android.content.pm.Signature
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.BackEventCompat
import androidx.compose.runtime.snapshots.Snapshot
import io.legado.app.R
import io.legado.app.constant.PreferKey
import io.legado.app.data.appDb
import io.legado.app.data.entities.BookGroup
import io.legado.app.help.config.AppConfig
import io.legado.app.help.config.MainLayoutPresetConfig
import io.legado.app.help.config.NavigationBarIconConfig
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.service.BaseReadAloudService
import io.legado.app.ui.main.bookshelf.style2.BookshelfFragment2
import io.legado.app.ui.config.ConfigActivity
import io.legado.app.ui.config.ConfigTag
import io.legado.app.ui.config.AppearanceSettingsRoutes
import io.legado.app.ui.config.AppearanceSection
import io.legado.app.ui.config.ThemeConfigFragment
import io.legado.app.ui.config.AiConfigFragment
import io.legado.app.utils.defaultSharedPreferences
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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
import java.time.Duration
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Actual MainActivity dispatcher ownership. Platform animation pixels still require a real device. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w390dp-h820dp-mdpi", application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeMainRootBackTest {
    @Test fun actualFolderAndTabCancelCommitAndQuietRootRelease() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        assumeTrue(System.getProperty("native.qa.mainShell.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.themeMode, PreferKey.defaultHomePage,
            PreferKey.mainDoubleBackExit, PreferKey.bookGroupStyle, PreferKey.showDiscovery,
            PreferKey.showRss, PreferKey.showReadRecord, PreferKey.mergeDiscoveryRss, PreferKey.bottomBarLayoutMode)
        val saved = prefs.all.filterKeys { it in keys }
        val oldEink = AppConfig.isEInkMode
        val oldTheme = AppConfig.themeMode
        val group = 8L
        try {
            // Isolated fixture only, matching existing actual Main shell setup.
            prefs.edit().putString(PreferKey.themeMode, "1").putString(PreferKey.defaultHomePage, "bookshelf")
                .remove(PreferKey.mainDoubleBackExit).putBoolean(PreferKey.showDiscovery, true)
                .putBoolean(PreferKey.showRss, true).putBoolean(PreferKey.showReadRecord, true)
                .putBoolean(PreferKey.mergeDiscoveryRss, false).putString(PreferKey.bottomBarLayoutMode, "standard").commit()
            AppConfig.themeMode = "1"
            AppConfig.isEInkMode = false
            AppConfig.bookGroupStyle = 1
            assertTrue("Fresh fixture must not have active read-aloud", BaseReadAloudService.pause)
            UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(glass = false))
            val seed = FutureTask {
                appDb.bookGroupDao.insert(BookGroup(BookGroup.IdAll, "全部"), BookGroup(group, "Back fixture"))
            }
            Thread(seed).start()
            seed.get(20, TimeUnit.SECONDS)
            // Skip postCreate network/backup startup, just as the existing actual Main shell fixture does.
            val owner = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
            try {
                val a = owner.get()
                // On API 35 the locale/font Context can lack a display during
                // early creation; verify real window display policy, not a
                // suppressed refresh call or an invented display ID.
                @Suppress("DEPRECATION")
                val windowDisplay = a.window.decorView.display ?: a.windowManager.defaultDisplay
                val oldHighRefresh = AppConfig.useHighRefreshRate
                try {
                    val mode = windowDisplay.mode
                    val sameResolution = windowDisplay.supportedModes.filter {
                        it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight
                    }
                    for (high in listOf(false, true)) {
                        AppConfig.useHighRefreshRate = high
                        a.applyPreferredRefreshRate()
                        val expected = if (high) sameResolution.maxByOrNull { it.refreshRate }
                            else sameResolution.filter { it.refreshRate <= 61f }.maxByOrNull { it.refreshRate }
                                ?: sameResolution.minByOrNull { it.refreshRate }
                        assertEquals(expected?.modeId ?: 0, a.window.attributes.preferredDisplayModeId)
                        assertEquals(expected?.refreshRate ?: if (high) 0f else 60f,
                            a.window.attributes.preferredRefreshRate, .001f)
                    }
                } finally {
                    AppConfig.useHighRefreshRate = oldHighRefresh
                    a.applyPreferredRefreshRate()
                }
                val dispatcher = a.onBackPressedDispatcher
                val root = a.findViewById<View>(android.R.id.content)
                fun settle() {
                    repeat(3) {
                        Snapshot.sendApplyNotifications()
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
                        root.layout(0, 0, 390, 820)
                    }
                }
                fun await(reason: String, predicate: () -> Boolean) {
                    repeat(60) {
                        settle()
                        if (predicate()) return
                        Thread.sleep(20)
                    }
                    fail(reason)
                }
                fun cancelGesture() {
                    dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 100f, 0f, BackEventCompat.EDGE_LEFT))
                    dispatcher.dispatchOnBackProgressed(BackEventCompat(90f, 100f, 0.55f, BackEventCompat.EDGE_LEFT))
                    dispatcher.dispatchOnBackCancelled()
                }
                var shelf: BookshelfFragment2? = null
                await("Actual style-2 bookshelf attached") {
                    shelf = a.supportFragmentManager.fragments.filterIsInstance<BookshelfFragment2>()
                        .firstOrNull { it.rootBackViewReady }
                    shelf != null
                }
                val books = checkNotNull(shelf)
                assertTrue("Default double-back remains enabled", dispatcher.hasEnabledCallbacks())
                prefs.edit().putBoolean(PreferKey.mainDoubleBackExit, false).commit()
                await("Quiet root callback released") { !dispatcher.hasEnabledCallbacks() }

                books.switchToGroupId(group)
                assertTrue("Real folder retains callback", dispatcher.hasEnabledCallbacks())
                cancelGesture()
                assertEquals("Cancelled gesture has no folder mutation", group, books.groupId)
                dispatcher.onBackPressed()
                assertEquals(BookGroup.IdRoot, books.groupId)
                await("Folder return releases root") { !dispatcher.hasEnabledCallbacks() }

                assertTrue(a.selectAdjacentMainPage(1))
                await("Real non-shelf tab owns callback") { dispatcher.hasEnabledCallbacks() }
                cancelGesture()
                assertTrue(dispatcher.hasEnabledCallbacks())
                dispatcher.onBackPressed()
                await("Tab return releases root without finishing") { !dispatcher.hasEnabledCallbacks() }
                assertFalse(a.isFinishing)

                // Preference restoration reclaims only the app's historical two-tap behavior.
                prefs.edit().putBoolean(PreferKey.mainDoubleBackExit, true).commit()
                await("Double-back reclaimed") { dispatcher.hasEnabledCallbacks() }
            } finally {
                owner.pause().stop().destroy()
            }
        } finally {
            AppConfig.themeMode = oldTheme
            AppConfig.isEInkMode = oldEink
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }

    @Test fun actualSidebarRevealCancelCommitAndStaleTerminalLease() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        assumeTrue(System.getProperty("native.qa.mainShell.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.themeMode, PreferKey.defaultHomePage,
            PreferKey.mainDoubleBackExit, PreferKey.bookGroupStyle, PreferKey.bottomBarLayoutMode,
            PreferKey.bottomBarSidebarGravity, PreferKey.mainLayoutPreset, PreferKey.defaultTopBarStyle,
            PreferKey.navigationBarPackageDay, PreferKey.navigationBarPackageNight,
            PreferKey.topBarPackageDay, PreferKey.topBarPackageNight, PreferKey.defaultTopBarShowSearch,
            PreferKey.floatingBottomBarHideSearch, PreferKey.bottomBarEffectMode,
            PreferKey.liquidGlassLevel, PreferKey.frostedGlassLevel, PreferKey.mergeDiscoveryRss)
        val saved = prefs.all.filterKeys { it in keys }
        val oldEink = AppConfig.isEInkMode
        val oldTheme = AppConfig.themeMode
        try {
            prefs.edit().putString(PreferKey.themeMode, "1").putString(PreferKey.defaultHomePage, "bookshelf")
                .putBoolean(PreferKey.mainDoubleBackExit, false).commit()
            // Main.onResume resolves the active navigation package/default
            // preset and reapplies its bottom mode; raw derived mode prefs
            // alone are overwritten by the default floating preset.
            MainLayoutPresetConfig.apply(app, MainLayoutPresetConfig.PRESET_SIDEBAR, notify = false)
            assertEquals(MainLayoutPresetConfig.PRESET_SIDEBAR, MainLayoutPresetConfig.currentPreset())
            assertEquals("sidebar", NavigationBarIconConfig.currentEntry(false).config.layoutMode)
            AppConfig.themeMode = "1"
            AppConfig.isEInkMode = false
            AppConfig.bookGroupStyle = 0
            assertTrue("Fresh fixture must not have active read-aloud", BaseReadAloudService.pause)
            UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(glass = false))
            val seed = FutureTask { appDb.bookGroupDao.insert(BookGroup(BookGroup.IdAll, "全部")) }
            Thread(seed).start()
            seed.get(20, TimeUnit.SECONDS)
            val owner = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
            try {
                val a = owner.get()
                val dispatcher = a.onBackPressedDispatcher
                val root = a.findViewById<View>(android.R.id.content)
                val content = a.findViewById<ViewGroup>(R.id.content_container)
                val panel = a.findViewById<View>(R.id.side_navigation_panel)
                val scrim = a.findViewById<View>(R.id.side_navigation_scrim)
                val pager = a.findViewById<androidx.viewpager.widget.ViewPager>(R.id.view_pager_main)
                assertTrue("Motion fixture must permit native animation", ValueAnimator.areAnimatorsEnabled())
                assertEquals("Main startup preserves effective sidebar preset", "sidebar", AppConfig.bottomBarLayoutMode)
                fun state() = "preset=${MainLayoutPresetConfig.currentPreset()}, mode=${AppConfig.bottomBarLayoutMode}, " +
                    "page=${pager.currentItem}, enabled=${dispatcher.hasEnabledCallbacks()}, " +
                    "content=${content.width}x${content.height}, panel=${panel.width}x${panel.height}@${panel.left}, " +
                    "panelShown=${panel.isShown}, translation=${panel.translationX}, " +
                    "scrimShown=${scrim.isShown}, alpha=${scrim.alpha}"
                fun settle() {
                    repeat(3) {
                        Snapshot.sendApplyNotifications()
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
                        root.layout(0, 0, 390, 820)
                    }
                }
                fun await(reason: String, predicate: () -> Boolean) {
                    repeat(60) {
                        settle()
                        if (predicate()) return
                        Thread.sleep(20)
                    }
                    fail("$reason: ${state()}")
                }
                fun openSidebar(fromEnd: Boolean) {
                    // Physical interior swipe uses the existing app sidebar gesture to open.
                    // Only the actual AndroidX dispatcher below produces predictive progress.
                    val width = content.width.toFloat()
                    val start = width / 2f
                    val end = if (fromEnd) width * .18f else width * .82f
                    val down = SystemClock.uptimeMillis()
                    fun send(action: Int, x: Float) {
                        val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, content.height / 2f, 0)
                        try { a.dispatchTouchEvent(e) } finally { e.recycle() }
                    }
                    send(MotionEvent.ACTION_DOWN, start)
                    send(MotionEvent.ACTION_MOVE, end)
                    send(MotionEvent.ACTION_UP, end)
                    await("Actual panel fully open") {
                        val correctEdge = if (fromEnd) panel.right >= content.width - 1 else panel.left <= 1
                        panel.isLaidOut && panel.width > 0 && panel.isShown && scrim.isShown &&
                            kotlin.math.abs(panel.translationX) <= 0.5f && scrim.alpha >= 0.999f && correctEdge
                    }
                    assertTrue(dispatcher.hasEnabledCallbacks())
                }
                fun startAndProgress(fromEnd: Boolean, progress: Float) {
                    val edge = if (fromEnd) BackEventCompat.EDGE_RIGHT else BackEventCompat.EDGE_LEFT
                    val x = if (fromEnd) content.width.toFloat() else 0f
                    val y = content.height / 2f
                    dispatcher.dispatchOnBackStarted(BackEventCompat(x, y, 0f, edge))
                    dispatcher.dispatchOnBackProgressed(BackEventCompat(x, y, progress, edge))
                }
                fun assertClosed() = await("Actual panel close completed") {
                    !scrim.isShown && kotlin.math.abs(panel.translationX) >= panel.width
                }
                await("Quiet shelf before sidebar") {
                    val shelf = a.supportFragmentManager.fragments.filterIsInstance<io.legado.app.ui.main.bookshelf.style1.BookshelfFragment1>()
                        .any { it.isAdded && it.isResumed && it.view?.isShown == true }
                    shelf && content.width > 0 && content.height > 0 && panel.isLaidOut && panel.width > 0 &&
                        panel.isShown && !scrim.isShown && panel.translationX <= -panel.width &&
                        !dispatcher.hasEnabledCallbacks()
                }
                openSidebar(fromEnd = false)
                val initialPage = pager.currentItem
                val originalChildren = content.childCount
                val access = listOf(content.importantForAccessibility, panel.importantForAccessibility,
                    scrim.importantForAccessibility, scrim.isFocusable, scrim.isClickable)
                startAndProgress(fromEnd = false, progress = 0.5f)
                assertTrue("Left sidebar retreats from real content", panel.translationX <= -panel.width * 0.5f)
                assertEquals(0.5f, scrim.alpha, 0.02f)
                assertTrue("Transparent scrim still owns interaction", scrim.isShown && scrim.isClickable)
                assertSame(content, a.findViewById<ViewGroup>(R.id.content_container))
                assertEquals(originalChildren, content.childCount)
                assertEquals(initialPage, pager.currentItem)
                assertEquals(access, listOf(content.importantForAccessibility, panel.importantForAccessibility,
                    scrim.importantForAccessibility, scrim.isFocusable, scrim.isClickable))
                dispatcher.dispatchOnBackCancelled()
                assertEquals(0f, panel.translationX, 0.5f)
                assertEquals(1f, scrim.alpha, 0.02f)
                assertTrue(dispatcher.hasEnabledCallbacks())

                // An external real close changes the target. Its original native
                // terminal must be consumed, never forwarded to native root.
                startAndProgress(fromEnd = false, progress = 0.6f)
                assertTrue(scrim.performClick())
                assertClosed()
                assertTrue("In-flight old callback holds terminal lease", dispatcher.hasEnabledCallbacks())
                dispatcher.onBackPressed()
                assertFalse(a.isFinishing)
                assertFalse("Old terminal released without leaving root", dispatcher.hasEnabledCallbacks())

                // Same route name, different opening: stale release must not
                // close the newly opened panel, regardless of edge direction.
                openSidebar(fromEnd = false)
                startAndProgress(fromEnd = false, progress = 0.45f)
                assertTrue(scrim.performClick())
                assertClosed()
                openSidebar(fromEnd = true)
                dispatcher.onBackPressed()
                assertEquals(0f, panel.translationX, 0.5f)
                assertEquals(1f, scrim.alpha, 0.02f)
                assertTrue(dispatcher.hasEnabledCallbacks())

                startAndProgress(fromEnd = true, progress = 0.75f)
                assertTrue("Right sidebar retreats towards its own edge", panel.translationX >= panel.width * 0.75f)
                assertEquals(0.25f, scrim.alpha, 0.02f)
                assertEquals(initialPage, pager.currentItem)
                dispatcher.onBackPressed()
                assertClosed()
                assertFalse(dispatcher.hasEnabledCallbacks())
                assertFalse(a.isFinishing)
            } finally { owner.pause().stop().destroy() }
        } finally {
            AppConfig.themeMode = oldTheme
            AppConfig.isEInkMode = oldEink
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }

    @Test fun actualSettingRoutesReleaseNativeRootAndRetainWindowOwner() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        assumeTrue(System.getProperty("native.qa.mainShell.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.themeMode)
        val saved = prefs.all.filterKeys { it in keys }
        val oldEink = AppConfig.isEInkMode
        val oldTheme = AppConfig.themeMode
        try {
            AppConfig.themeMode = "1"
            AppConfig.isEInkMode = false
            UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(glass = false))
            val routes = listOf(
                Intent(app, ConfigActivity::class.java).putExtra("configTag", ConfigTag.THEME_CONFIG),
                Intent(app, ConfigActivity::class.java).putExtra("configTag", ConfigTag.THEME_CONFIG)
                    .putExtra(AppearanceSettingsRoutes.SECTION_EXTRA, AppearanceSection.EFFECTS.name),
                Intent(app, ConfigActivity::class.java).putExtra("configTag", ConfigTag.AI_CONFIG)
            )
            for (intent in routes) {
                val owner = Robolectric.buildActivity(ConfigActivity::class.java, intent).create().start().resume().visible()
                try {
                    val activity = owner.get()
                    val root = activity.window.decorView
                    repeat(12) {
                        Snapshot.sendApplyNotifications()
                        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                        activity.supportFragmentManager.executePendingTransactions()
                        root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
                        root.layout(0, 0, 390, 820)
                    }
                    val fragment = activity.supportFragmentManager.findFragmentById(R.id.configFrameLayout)
                    assertTrue("Actual settings fragment is resumed", fragment?.isResumed == true)
                    assertTrue("Actual setting route is mounted", fragment?.view?.isAttachedToWindow == true)
                    if (intent.getStringExtra("configTag") == ConfigTag.AI_CONFIG) {
                        assertTrue(fragment is AiConfigFragment)
                    } else {
                        assertTrue(fragment is ThemeConfigFragment)
                    }
                    assertFalse("Quiet actual settings page must release the system Back owner",
                        activity.onBackPressedDispatcher.hasEnabledCallbacks())
                    // Synthetic AndroidX dispatch must not mutate the visible page; the actual
                    // OS cross-activity held preview and commit require physical-input proof.
                    val dispatcher = activity.onBackPressedDispatcher
                    dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 410f, .25f, BackEventCompat.EDGE_LEFT))
                    dispatcher.dispatchOnBackProgressed(BackEventCompat(40f, 410f, .65f, BackEventCompat.EDGE_LEFT))
                    dispatcher.dispatchOnBackCancelled()
                    assertSame(fragment, activity.supportFragmentManager.findFragmentById(R.id.configFrameLayout))
                    assertFalse(activity.isFinishing)
                    assertFalse(dispatcher.hasEnabledCallbacks())
                } finally { owner.pause().stop().destroy() }
            }
        } finally {
            AppConfig.themeMode = oldTheme
            AppConfig.isEInkMode = oldEink
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }

    @Test fun actualQuietOrdinaryRootsAndEinkFallback() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        assumeTrue(System.getProperty("native.qa.mainShell.enabled") == "true")
        val app = RuntimeEnvironment.getApplication()
        app.injectAsAppCtx()
        @Suppress("DEPRECATION")
        val fixture = checkNotNull(shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName))
        @Suppress("DEPRECATION")
        if (fixture.signatures.isNullOrEmpty()) fixture.signatures = arrayOf(Signature(byteArrayOf(11, 12, 13)))
        val prefs = app.defaultSharedPreferences
        val keys = UiDesignPreferences.keys + setOf(PreferKey.themeMode)
        val saved = prefs.all.filterKeys { it in keys }
        val oldEink = AppConfig.isEInkMode
        val oldTheme = AppConfig.themeMode
        try {
            AppConfig.themeMode = "1"
            AppConfig.isEInkMode = false
            for (engine in io.legado.app.lib.theme.UiDesignEngine.entries) {
                UiDesignPreferences.write(app, UiDesignPreferences.read(app).copy(engine = engine, glass = false))
                val routes = listOf(io.legado.app.ui.about.AboutActivity::class.java,
                    io.legado.app.ui.config.BookInfoManageActivity::class.java)
                for (route in routes) {
                    val owner = Robolectric.buildActivity(route).create().start().resume().visible()
                    try {
                        val activity = owner.get()
                        val root = activity.window.decorView
                        repeat(12) {
                            Snapshot.sendApplyNotifications()
                            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                            activity.supportFragmentManager.executePendingTransactions()
                            root.measure(View.MeasureSpec.makeMeasureSpec(390, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(820, View.MeasureSpec.EXACTLY))
                            root.layout(0, 0, 390, 820)
                        }
                        assertTrue("Actual quiet route ${route.simpleName} attached", root.isAttachedToWindow)
                        assertTrue("Actual quiet route ${route.simpleName} measured", root.width > 0 && root.height > 0)
                        val dispatcher = activity.onBackPressedDispatcher
                        assertFalse("Quiet ${route.simpleName} must release Android Back", dispatcher.hasEnabledCallbacks())
                        dispatcher.dispatchOnBackStarted(BackEventCompat(0f, 410f, .25f, BackEventCompat.EDGE_LEFT))
                        dispatcher.dispatchOnBackProgressed(BackEventCompat(40f, 410f, .65f, BackEventCompat.EDGE_LEFT))
                        dispatcher.dispatchOnBackCancelled()
                        assertFalse(activity.isFinishing)
                        assertSame(root, activity.window.decorView)
                        assertFalse(dispatcher.hasEnabledCallbacks())
                    } finally { owner.pause().stop().destroy() }
                }
            }
            AppConfig.isEInkMode = true
            val owner = Robolectric.buildActivity(io.legado.app.ui.about.AboutActivity::class.java)
                .create().start().resume().visible()
            try {
                val activity = owner.get()
                assertTrue("E-ink keeps original terminal Back owner", activity.onBackPressedDispatcher.hasEnabledCallbacks())
                activity.onBackPressedDispatcher.onBackPressed()
                assertTrue(activity.isFinishing)
            } finally { owner.pause().stop().destroy() }
        } finally {
            AppConfig.themeMode = oldTheme
            AppConfig.isEInkMode = oldEink
            prefs.edit().also { editor ->
                keys.forEach { editor.remove(it) }
                saved.forEach { (key, value) -> when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Long -> editor.putLong(key, value)
                    is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
                    else -> Unit
                } }
            }.commit()
        }
    }

}
