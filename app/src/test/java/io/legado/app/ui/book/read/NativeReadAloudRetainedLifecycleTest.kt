package io.legado.app.ui.book.read

import android.animation.ValueAnimator
import android.app.Application
import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import io.legado.app.constant.Status
import io.legado.app.help.config.AppConfig
import io.legado.app.lib.theme.UiDesignColorMode
import io.legado.app.lib.theme.UiDesignEngine
import io.legado.app.lib.theme.UiDesignPreferences
import io.legado.app.model.ReadBook
import io.legado.app.service.BaseReadAloudService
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

/** Real Compose 1.12 view/owner wiring and lifecycle, simulated playback state; not Android 16 hardware. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class NativeReadAloudRetainedLifecycleTest {
    @Before fun resources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    @Test fun actualMenuAndPanelOwnSeparateStoresAndDisposePendingResumeBeforeRemount() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        activity.setContentView(root)
        val menuHost = FrameLayout(activity)
        val panelHost = FrameLayout(activity)
        root.addView(menuHost, FrameLayout.LayoutParams(-1, 200))
        root.addView(panelHost, FrameLayout.LayoutParams(-1, 200))
        var starts = 0
        var stops = 0
        val panel = ReaderPanelComposition(panelHost, { FrameLayout.LayoutParams(-1, -1) }) {
            DisposableEffect(Unit) { starts++; onDispose { stops++ } }
        }
        val menu = ReaderMenuComposition(menuHost) {}
        try {
            repeat(4) {
                menu.mount()
                val player = panel.mount()
                settle(root)
                val menuView = menuHost.getChildAt(0) as ComposeView
                val menuStore = assertLocalStore(menuView, activity)
                val playerStore = assertLocalStore(player, activity)
                assertNotSame(menuStore, playerStore)
                assertNotEquals(menuView.id, player.id)

                // In 1.12 resume schedules the lifecycle-store end at a future frame.
                // Remove the children before advancing the main/frame queues and recreate.
                controller.pause().stop().restart().start().resume().visible()
                panel.unmount()
                menu.unmount()
                val replacement = panel.mount()
                assertNotSame(player, replacement)
                menu.mount()
                settle(root)
                assertTrue("Removed panel owner not cleared", storeKeys(playerStore).isEmpty())
                assertTrue("Removed menu owner not cleared", storeKeys(menuStore).isEmpty())
                assertNotSame(playerStore, assertLocalStore(replacement, activity))
                panel.unmount()
                menu.unmount()
                settle(root)
                assertEquals(0, panelHost.childCount)
                assertEquals(0, menuHost.childCount)
            }
            assertEquals(8, starts)
            assertEquals(starts, stops)
            assertFalse("Reader transient stores leaked into Activity",
                storeKeys(activity.viewModelStore).any { it.contains("LifecycleRetainedValuesStoreOwner") })
        } finally {
            panel.unmount()
            menu.unmount()
            controller.pause().stop().destroy()
        }
    }

    @Test fun activeAppWideCapsuleRetiresOnPauseAndPlaybackUpdatesCannotRemount() {
        val controller = Robolectric.buildActivity(CapsuleActivity::class.java).setup()
        val activity = controller.get()
        val lifecycle = ReadAloudAppWideCapsuleController
        val running = BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible = true }
        val wasRunning = running.getBoolean(null)
        val wasEnabled = AppConfig.readAloudCapsuleGlobalInApp
        try {
            AppConfig.readAloudCapsuleGlobalInApp = true
            running.setBoolean(null, true)
            lifecycle.onActivityResumed(activity)
            val decor = activity.window.decorView as ViewGroup
            settle(decor)
            repeat(4) {
                val first = composeChildren(decor).single()
                val firstStore = assertLocalStore(first, activity)
                lifecycle.onActivityPaused(activity)
                controller.pause()
                repeat(3) { lifecycle.requestSync() }
                settle(decor)
                assertTrue(composeChildren(decor).isEmpty())
                assertTrue(storeKeys(firstStore).isEmpty())
                assertTrue(BaseReadAloudService.isRun)

                lifecycle.onActivityStopped(activity)
                controller.stop()
                repeat(3) { lifecycle.requestSync() }
                assertTrue(composeChildren(decor).isEmpty())
                controller.restart().start().resume().visible()
                lifecycle.onActivityResumed(activity)
                settle(decor)
                val next = composeChildren(decor).single()
                assertNotSame(first, next)
                assertNotSame(firstStore, assertLocalStore(next, activity))
            }
        } finally {
            lifecycle.onActivityPaused(activity)
            running.setBoolean(null, wasRunning)
            AppConfig.readAloudCapsuleGlobalInApp = wasEnabled
            lifecycle.onActivityStopped(activity)
            controller.pause().stop().destroy()
            lifecycle.onActivityDestroyed(activity)
        }
    }

    // Keep individual named methods for fresh-JVM method filtering (rather than one
    // multi-SDK method whose Robolectric generated display names contain [SDK]).
    @Test @Config(sdk = [35], application = Application::class, manifest = Config.NONE)
    fun actualMenuAndPanelOwnSeparateStoresOnApi35() =
        actualMenuAndPanelOwnSeparateStoresAndDisposePendingResumeBeforeRemount()

    @Test @Config(sdk = [35], application = Application::class, manifest = Config.NONE)
    fun activeAppWideCapsuleRetiresOnPauseOnApi35() =
        activeAppWideCapsuleRetiresOnPauseAndPlaybackUpdatesCannotRemount()

    @Test fun actualReaderPlayerPhaseContinuesWithoutMountWhileBackgrounded() {
        val controller = Robolectric.buildActivity(CapsuleActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val player = ReadAloudPlayerPanel(activity).apply { visibility = View.GONE }
        root.addView(player, FrameLayout.LayoutParams(-1, -1))
        activity.setContentView(root)
        val running = BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible = true }
        val pause = BaseReadAloudService::class.java.getDeclaredField("pause").apply { isAccessible = true }
        val wasRunning = running.getBoolean(null)
        val wasPaused = pause.getBoolean(null)
        val wasEInk = AppConfig.isEInkMode
        try {
            // Native UI fixture uses simulated service flags only: no real audio, plugin
            // network, book download or service invocation. Disable transition motion so
            // the lifecycle/phase assertions don't depend on real-time animation duration.
            AppConfig.isEInkMode = true
            running.setBoolean(null, true)
            pause.setBoolean(null, false)
            player.setForegroundActive(true)
            player.showCapsule(force = true)
            settle(root)
            assertTrue(player.isAnyOverlayActive())
            assertFalse(player.isExpanded())
            val collapsed = composeChildren(player).single()
            val collapsedStore = assertLocalStore(collapsed, activity)

            player.setForegroundActive(false)
            controller.pause()
            controller.stop()
            assertTrue(composeChildren(player).isEmpty())
            assertTrue(storeKeys(collapsedStore).isEmpty())

            // A pending open or playback callback while paused changes only the logical
            // phase. The service is still running and no Compose tree is mounted.
            player.openFromBottom(force = true)
            settle(root)
            assertTrue(player.isExpanded())
            assertTrue(player.isAnyOverlayActive())
            assertTrue(composeChildren(player).isEmpty())
            assertTrue(BaseReadAloudService.isRun)

            controller.restart().start().resume().visible()
            player.setForegroundActive(true)
            settle(root)
            val expanded = composeChildren(player).single()
            val expandedStore = assertLocalStore(expanded, activity)
            assertNotSame(collapsed, expanded)
            assertNotSame(collapsedStore, expandedStore)
            assertTrue(player.isFullPanelActive())
            assertExpandedPlayerLayout(expanded)
            pause.setBoolean(null, true)
            player.onAloudState(Status.PAUSE)
            settle(root)
            assertTrue(BaseReadAloudService.isRun)
            assertTrue(player.isExpanded())
            assertSame(expanded, composeChildren(player).single())
            assertExpandedPlayerLayout(expanded)

            // Stop must retire the UI and no subsequent foreground activation may
            // unexpectedly resurrect the previous playback panel.
            running.setBoolean(null, false)
            player.onAloudState(Status.STOP)
            settle(root)
            assertFalse(player.isAnyOverlayActive())
            assertTrue(composeChildren(player).isEmpty())
            assertTrue(storeKeys(expandedStore).isEmpty())
            player.setForegroundActive(false)
            player.setForegroundActive(true)
            settle(root)
            assertTrue(composeChildren(player).isEmpty())
        } finally {
            player.setForegroundActive(false)
            running.setBoolean(null, wasRunning)
            pause.setBoolean(null, wasPaused)
            AppConfig.isEInkMode = wasEInk
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [35], application = Application::class, manifest = Config.NONE)
    fun actualReaderPlayerPhaseContinuesWithoutMountOnApi35() =
        actualReaderPlayerPhaseContinuesWithoutMountWhileBackgrounded()

    @Test fun actualExpandedPlayerHotSwitchKeepsRetainedStoreAndReadingPosition() {
        val controller = Robolectric.buildActivity(CapsuleActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val player = ReadAloudPlayerPanel(activity).apply { visibility = View.GONE }
        root.addView(player, FrameLayout.LayoutParams(-1,-1))
        activity.setContentView(root)
        val running = BaseReadAloudService::class.java.getDeclaredField("isRun").apply { isAccessible = true }
        val pause = BaseReadAloudService::class.java.getDeclaredField("pause").apply { isAccessible = true }
        val stateGetter = ReadAloudPlayerPanel::class.java.getDeclaredMethod("getUiState").apply { isAccessible = true }
        fun playerState() = stateGetter.invoke(player) as ReadAloudPlayerPanel.PlayerUiState
        val durationSetter = ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType)
        val durationGetter = ValueAnimator::class.java.getMethod("getDurationScale")
        val oldDuration = durationGetter.invoke(null) as Float
        val wasRunning = running.getBoolean(null)
        val wasPaused = pause.getBoolean(null)
        val wasEInk = AppConfig.isEInkMode
        val oldSettings = UiDesignPreferences.read(activity)
        val oldChapter = ReadBook.durChapterIndex
        val oldPosition = ReadBook.durChapterPos
        try {
            // A real native Compose owner/layout and preference change, simulated
            // running service flags only. Keep animations at platform scale 0,
            // without using eInk to force both themes to the Miuix branch.
            AppConfig.isEInkMode = false
            durationSetter.invoke(null,0f)
            assertFalse("Fixture must really disable reader motion",
                readerMotionEnabled(activity,true))
            fun select(engine: UiDesignEngine) {
                UiDesignPreferences.write(activity,oldSettings.copy(engine=engine,
                    colorMode=UiDesignColorMode.SEED, glass=false, uiFontScale=10))
                settle(root)
                assertEquals(engine,UiDesignPreferences.read(activity).engine)
            }
            select(UiDesignEngine.MATERIAL_EXPRESSIVE)
            running.setBoolean(null,true)
            pause.setBoolean(null,false)
            ReadBook.durChapterIndex = 7
            ReadBook.durChapterPos = 123
            player.setForegroundActive(true)
            player.openFromBottom(force=true)
            settle(root)
            assertTrue(player.isFullPanelActive())
            val expanded = composeChildren(player).single()
            val store = assertLocalStore(expanded,activity)
            val before = playerState()
            val chapter = ReadBook.durChapterIndex
            val position = ReadBook.durChapterPos
            assertEquals(7,chapter)
            assertEquals(123,position)
            assertExpandedPlayerLayout(expanded)
            repeat(2) {
                for (engine in listOf(UiDesignEngine.MIUIX,UiDesignEngine.MATERIAL_EXPRESSIVE)) {
                    select(engine)
                    assertTrue("Theme switch must not stop simulated running playback",BaseReadAloudService.isRun)
                    assertFalse(pause.getBoolean(null))
                    assertTrue(player.isFullPanelActive())
                    assertSame(expanded,composeChildren(player).single())
                    assertSame(store,assertLocalStore(expanded,activity))
                    val after = playerState()
                    assertEquals(before.mode,after.mode)
                    assertEquals(before.chapterKey,after.chapterKey)
                    assertEquals(before.currentCueIndex,after.currentCueIndex)
                    assertEquals(before.progress,after.progress)
                    assertEquals(chapter,ReadBook.durChapterIndex)
                    assertEquals(position,ReadBook.durChapterPos)
                    assertExpandedPlayerLayout(expanded)
                }
            }
            // Narrow portrait + 1.4x text in the real running player. Native
            // four-feature strip must scroll the final role action into full
            // reach instead of truncating or shrinking it below a touch target.
            UiDesignPreferences.write(activity,oldSettings.copy(
                engine=UiDesignEngine.MATERIAL_EXPRESSIVE, colorMode=UiDesignColorMode.SEED,
                glass=false,uiFontScale=14))
            settle(root,320,540)
            assertNarrowFeaturesReachable(expanded,root)
            assertSame(store,assertLocalStore(expanded,activity))
            assertEquals(chapter,ReadBook.durChapterIndex)
            assertEquals(position,ReadBook.durChapterPos)
            assertTrue(BaseReadAloudService.isRun)
        } finally {
            player.setForegroundActive(false)
            running.setBoolean(null,wasRunning)
            pause.setBoolean(null,wasPaused)
            ReadBook.durChapterIndex = oldChapter
            ReadBook.durChapterPos = oldPosition
            AppConfig.isEInkMode = wasEInk
            UiDesignPreferences.write(activity,oldSettings)
            durationSetter.invoke(null,oldDuration)
            controller.pause().stop().destroy()
        }
    }

    @Test @Config(sdk = [35], application = Application::class, manifest = Config.NONE)
    fun actualExpandedPlayerHotSwitchKeepsRetainedStoreOnApi35() =
        actualExpandedPlayerHotSwitchKeepsRetainedStoreAndReadingPosition()

    /**
     * Native UI bounds from the actual resumed reader tree, not a new test-only
     * control panel or visual-only mock. Verify that playback still owns a single
     * interactive tree and the floating dock does not cover its reading viewport.
     */
    private fun findRoot(node: View): ViewRootForTest? {
        if (node is ViewRootForTest) return node
        if (node is ViewGroup) for (i in 0 until node.childCount) {
            findRoot(node.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun assertNarrowFeaturesReachable(view: ComposeView, root: View) {
        val owner = checkNotNull(findRoot(view)).semanticsOwner
        fun tag(name: String) = checkNotNull(owner.getAllSemanticsNodes(true).firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == name
        }) { "Missing narrow real player node $name" }
        val strip = tag("player-features-strip")
        val first = tag("player-feature-chapter")
        assertTrue("Reading area remains reachable on narrow UI",tag("player-mode-pager").boundsInRoot.height>0f)
        val dp = view.resources.displayMetrics.density
        assertTrue("First chapter action still reachable",first.boundsInRoot.width>=48*dp-1f &&
            first.boundsInRoot.height>=48*dp-1f)
        val scroll = checkNotNull(strip.config.getOrNull(SemanticsActions.ScrollBy)?.action) {
            "Large-font feature strip must expose real horizontal scrolling"
        }
        val range = checkNotNull(strip.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange))
        val remaining = range.maxValue() - range.value()
        assertTrue("Large-font strip really has offscreen content",remaining > 0f)
        assertTrue(scroll(remaining,0f))
        val dispatch = checkNotNull(findRoot(view)).view
        fun drawActualFrame() {
            // Robolectric's manually measured View tree does not necessarily run
            // a same-size placement-only invalidation until actual dispatchDraw.
            // Render a real frame before measuring clipped/touch coordinates.
            // No test writes a ScrollState value or production layout position.
            dispatch.requestLayout()
            view.requestLayout()
            root.requestLayout()
            settle(root,320,540)
            val frame = android.graphics.Bitmap.createBitmap(320,540,android.graphics.Bitmap.Config.ARGB_8888)
            try { root.draw(android.graphics.Canvas(frame)) } finally { frame.recycle() }
        }
        repeat(2) { drawActualFrame() }
        val updatedRange = checkNotNull(tag("player-features-strip").config
            .getOrNull(SemanticsProperties.HorizontalScrollAxisRange))
        assertEquals("Actual native scroll reaches its measured end",updatedRange.maxValue(),
            updatedRange.value(),1f)
        val end = tag("player-feature-characters")
        val bounds = end.boundsInRoot
        val touch = end.touchBoundsInRoot
        val viewport = tag("player-features-strip").boundsInRoot
        fun fullyReachable(rect: androidx.compose.ui.geometry.Rect): Boolean =
            rect.width>=48*dp-1f && rect.height>=48*dp-1f &&
                rect.left>=viewport.left-1f && rect.right<=viewport.right+1f &&
                rect.top>=viewport.top-1f && rect.bottom<=viewport.bottom+1f
        assertTrue("Last role action fully reachable: $bounds inside $viewport",fullyReachable(bounds))
        assertTrue("Last role touch bounds fully reachable: $touch",fullyReachable(touch))
        assertEquals("Actual entire measured role width is visible",end.size.width.toFloat(),bounds.width,1f)
        assertEquals("Actual entire measured role height is visible",end.size.height.toFloat(),bounds.height,1f)
        assertTrue("Role label preserved",end.config.getOrNull(SemanticsProperties.Text)?.any {
            it.text.contains("角色")
        } == true)
        assertTrue("Role action retains native accessibility click",
            end.config.getOrNull(SemanticsActions.OnClick)?.action!=null)
        fun actualTap() {
            val t = android.os.SystemClock.uptimeMillis()
            for (action in listOf(android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP)) {
                val eventTime = if (action == android.view.MotionEvent.ACTION_DOWN) t else t+16L
                val event = android.view.MotionEvent.obtain(t,eventTime,action,bounds.center.x,bounds.center.y,0)
                try {
                    assertTrue("Actual role dock touch consumed: $action",dispatch.dispatchTouchEvent(event))
                } finally { event.recycle() }
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            }
            drawActualFrame()
        }
        actualTap()
        assertEquals("Actual role sheet opens on physical tap",true,
            tag("player-feature-characters").config.getOrNull(SemanticsProperties.Selected))
        actualTap()
        assertEquals("Actual sheet dismisses on second/outside tap",false,
            tag("player-feature-characters").config.getOrNull(SemanticsProperties.Selected))
        println("Native narrow role bounds=$bounds touch=$touch viewport=$viewport scrollEnd=${updatedRange.value()}")
    }

    private fun assertExpandedPlayerLayout(view: ComposeView) {
        val nodes = checkNotNull(findRoot(view)).semanticsOwner.getAllSemanticsNodes(true)
        fun tagged(tag: String) = checkNotNull(nodes.firstOrNull {
            it.config.getOrNull(SemanticsProperties.TestTag) == tag
        }) { "Missing actual player node $tag" }
        val toolbar = tagged("player-top-bar").boundsInRoot
        val stage = tagged("player-mode-pager").boundsInRoot
        val dock = tagged("player-control-dock").boundsInRoot
        val progress = tagged("player-progress").boundsInRoot
        val globalRate = tagged("player-speed-global").boundsInRoot
        val correction = tagged("player-speed-correction").boundsInRoot
        assertTrue("Toolbar must be above the actual reading area", toolbar.bottom <= stage.top + 1f)
        assertTrue("Dock must not cover the reading area", stage.bottom <= dock.top + 1f)
        assertTrue("Reading viewport must remain reachable", stage.height > 0f)
        assertTrue("Progress above both rate controls", progress.bottom <= minOf(globalRate.top, correction.top) + 1f)
        for (tag in listOf("player-speed-global", "player-speed-correction",
            "player-transport-play", "player-feature-chapter", "player-feature-timer",
            "player-feature-engine", "player-feature-characters")) {
            val control = tagged(tag)
            assertTrue("$tag retains an actual click action",
                control.config.getOrNull(SemanticsActions.OnClick)?.action != null)
            val bounds = control.boundsInRoot
            val dp = view.resources.displayMetrics.density
            assertTrue("$tag is in the dock", bounds.top >= dock.top - 1f &&
                bounds.bottom <= dock.bottom + 1f && bounds.left >= dock.left - 1f &&
                bounds.right <= dock.right + 1f)
            assertTrue("$tag retains a 48dp touch target", bounds.width >= 48 * dp - 1f &&
                bounds.height >= 48 * dp - 1f)
        }
    }

    private fun assertLocalStore(view: ComposeView, activity: ComponentActivity): ViewModelStore {
        assertTrue(view.hasComposition)
        assertNotEquals(View.NO_ID, view.id)
        val viewLifecycleOwner = checkNotNull(view.findViewTreeLifecycleOwner())
        assertNotSame("Compose root must have a distinct lifecycle-owner identity", activity, viewLifecycleOwner)
        assertSame("Do not create or alter the host's actual lifecycle", activity.lifecycle, viewLifecycleOwner.lifecycle)
        assertSame(activity, view.findViewTreeSavedStateRegistryOwner())
        val owner = checkNotNull(view.findViewTreeViewModelStoreOwner())
        assertNotSame(activity.viewModelStore, owner.viewModelStore)
        // This verifies the actual AndroidX store, not just the VM owner tag: Compose
        // 1.12's context root resolution can ignore a VM-only override.
        val retainClass = "androidx.compose.ui.platform.LifecycleRetainedValuesStoreOwner"
        val retainKey = "androidx.lifecycle.ViewModelProvider.DefaultKey:$retainClass"
        assertTrue("Compose must really install its retained store locally", retainKey in storeKeys(owner.viewModelStore))
        val retained = ViewModelStore::class.java.getMethod("get", String::class.java)
            .invoke(owner.viewModelStore, retainKey)
        assertEquals(retainClass, checkNotNull(retained).javaClass.name)
        // All three native fixtures intentionally have no other Activity-owned Compose root.
        assertFalse("Transient store must not leak into Activity VM store", retainKey in storeKeys(activity.viewModelStore))
        return owner.viewModelStore
    }

    private fun storeKeys(store: ViewModelStore): Set<String> =
        ViewModelStore::class.java.getMethod("keys").invoke(store) as Set<String>

    private fun composeChildren(view: View): List<ComposeView> = when (view) {
        is ComposeView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { composeChildren(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun settle(root: View, width: Int = 360, height: Int = 640) {
        repeat(12) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
        }
    }

    class CapsuleActivity : AppCompatActivity() {
        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(androidx.appcompat.R.style.Theme_AppCompat_DayNight_NoActionBar)
            super.onCreate(savedInstanceState)
            setContentView(FrameLayout(this))
        }
    }
}
