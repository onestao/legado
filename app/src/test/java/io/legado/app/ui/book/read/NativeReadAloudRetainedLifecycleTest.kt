package io.legado.app.ui.book.read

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
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.findViewTreeViewModelStoreOwner
import androidx.savedstate.findViewTreeSavedStateRegistryOwner
import io.legado.app.constant.Status
import io.legado.app.help.config.AppConfig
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
            pause.setBoolean(null, true)
            player.onAloudState(Status.PAUSE)
            settle(root)
            assertTrue(BaseReadAloudService.isRun)
            assertTrue(player.isExpanded())
            assertSame(expanded, composeChildren(player).single())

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

    private fun assertLocalStore(view: ComposeView, activity: ComponentActivity): ViewModelStore {
        assertTrue(view.hasComposition)
        assertNotEquals(View.NO_ID, view.id)
        assertSame(activity, view.findViewTreeLifecycleOwner())
        assertSame(activity, view.findViewTreeSavedStateRegistryOwner())
        val owner = checkNotNull(view.findViewTreeViewModelStoreOwner())
        assertNotSame(activity.viewModelStore, owner.viewModelStore)
        // This verifies the actual AndroidX store, not just the VM owner tag: Compose
        // 1.12's context root resolution can ignore a VM-only override.
        assertTrue(storeKeys(owner.viewModelStore).any { it.contains("LifecycleRetainedValuesStoreOwner") })
        return owner.viewModelStore
    }

    private fun storeKeys(store: ViewModelStore): Set<String> =
        ViewModelStore::class.java.getMethod("keys").invoke(store) as Set<String>

    private fun composeChildren(view: View): List<ComposeView> = when (view) {
        is ComposeView -> listOf(view)
        is ViewGroup -> (0 until view.childCount).flatMap { composeChildren(view.getChildAt(it)) }
        else -> emptyList()
    }

    private fun settle(root: View) {
        repeat(12) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 360, 640)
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
