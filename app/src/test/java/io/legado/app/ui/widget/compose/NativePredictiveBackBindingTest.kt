package io.legado.app.ui.widget.compose

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Real AndroidX dispatcher and attached view owner, with synthetic native
 * event dispatch only. This is not a hardware/system gesture animation test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class NativePredictiveBackBindingTest {
    private class Owner : OnBackPressedDispatcherOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        var fallbackCount = 0
        override val onBackPressedDispatcher = OnBackPressedDispatcher(Runnable { fallbackCount++ })

        fun start() {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        }

        fun stop() = registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        fun restart() = registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
    }

    private fun event(progress: Float, edge: Int = BackEventCompat.EDGE_LEFT) =
        BackEventCompat(1f, 2f, progress, edge)

    private class Fixture {
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        val root = FrameLayout(activity)
        val firstWindow = FrameLayout(activity)
        val secondWindow = FrameLayout(activity)
        val view = View(activity)
        val first = Owner().apply { start() }
        val second = Owner().apply { start() }
        var target = PredictiveBackTarget(true, "detail", true)
        var preview = PredictiveBackPreview.Idle
        var committed = 0
        var commitAction: () -> Unit = { committed++ }
        val binding = AttachedPredictiveBackBinding(view, { target }, { preview = it }, { commitAction() })

        init {
            firstWindow.setViewTreeOnBackPressedDispatcherOwner(first)
            secondWindow.setViewTreeOnBackPressedDispatcherOwner(second)
            root.addView(firstWindow)
            root.addView(secondWindow)
            firstWindow.addView(view)
            activity.setContentView(root)
            check(view.isAttachedToWindow)
            binding.attach()
        }

        fun close() {
            binding.dispose()
            activityController.pause().stop().destroy()
        }
    }

    @Test fun actualDispatchedProgressCancelAndPressUseAttachedOwner() {
        val f = Fixture()
        try {
            val dispatcher = f.first.onBackPressedDispatcher
            assertTrue(dispatcher.hasEnabledCallbacks())
            assertFalse(f.second.onBackPressedDispatcher.hasEnabledCallbacks())
            dispatcher.dispatchOnBackStarted(event(0f))
            dispatcher.dispatchOnBackProgressed(event(.6f))
            assertEquals(PredictiveBackPreview(true, .6f, PredictiveBackEdge.LEFT), f.preview)
            assertEquals(0, f.committed)
            dispatcher.dispatchOnBackCancelled()
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            assertEquals(0, f.committed)
            dispatcher.dispatchOnBackStarted(event(.2f, BackEventCompat.EDGE_RIGHT))
            dispatcher.onBackPressed()
            assertEquals(1, f.committed)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
        } finally { f.close() }
    }

    @Test fun disabledAndDisposedInterceptorsLeaveDispatcherFallback() {
        val f = Fixture()
        try {
            val dispatcher = f.first.onBackPressedDispatcher
            f.target = f.target.copy(enabled = false)
            f.binding.refresh()
            assertFalse(dispatcher.hasEnabledCallbacks())
            dispatcher.onBackPressed()
            assertEquals(1, f.first.fallbackCount)
            assertEquals(0, f.committed)
            f.target = f.target.copy(enabled = true)
            f.binding.refresh()
            assertTrue(dispatcher.hasEnabledCallbacks())
            f.binding.dispose()
            dispatcher.onBackPressed()
            assertEquals(2, f.first.fallbackCount)
            assertEquals(0, f.committed)
        } finally { f.close() }
    }

    @Test fun routeReplacementDuringNativeGestureNeverCommitsNewDestination() {
        val f = Fixture()
        try {
            val dispatcher = f.first.onBackPressedDispatcher
            dispatcher.dispatchOnBackStarted(event(.1f))
            dispatcher.dispatchOnBackProgressed(event(.7f))
            f.target = f.target.copy(destinationKey = "replacement")
            f.binding.refresh()
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            dispatcher.onBackPressed()
            assertEquals(0, f.committed)
            dispatcher.dispatchOnBackStarted(event(.2f))
            dispatcher.onBackPressed()
            assertEquals(1, f.committed)
        } finally { f.close() }
    }

    @Test fun detachingAndReattachingMovesOnlyCallbackToNewWindowOwner() {
        val f = Fixture()
        try {
            val first = f.first.onBackPressedDispatcher
            first.dispatchOnBackStarted(event(.5f))
            assertTrue(f.preview.active)
            f.firstWindow.removeView(f.view)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            assertFalse(first.hasEnabledCallbacks())
            f.secondWindow.addView(f.view)
            assertTrue(f.view.isAttachedToWindow)
            assertTrue(f.second.onBackPressedDispatcher.hasEnabledCallbacks())
            // NavigationEvent 1.1.1 cancels the removed in-flight handler.
            // Its late release must not navigate the old window or the new owner.
            first.onBackPressed()
            assertEquals(0, f.first.fallbackCount)
            assertEquals(0, f.committed)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            // The stale terminal cleared the synthetic input's pending gesture.
            // Only a separate ordinary Back now reaches the old dispatcher fallback.
            first.onBackPressed()
            assertEquals(1, f.first.fallbackCount)
            assertEquals(0, f.committed)
            val second = f.second.onBackPressedDispatcher
            second.dispatchOnBackStarted(event(.2f))
            assertEquals(PredictiveBackPreview(true, .2f, PredictiveBackEdge.LEFT), f.preview)
            second.onBackPressed()
            assertEquals(1, f.committed)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
        } finally { f.close() }
    }

    @Test fun motionDisabledAndReentrantCommitDoNotDoubleNavigate() {
        val f = Fixture()
        try {
            f.target = f.target.copy(motionAllowed = false)
            f.binding.refresh()
            val dispatcher = f.first.onBackPressedDispatcher
            dispatcher.dispatchOnBackStarted(event(.9f))
            dispatcher.dispatchOnBackProgressed(event(.9f))
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            f.commitAction = {
                f.committed++
                dispatcher.onBackPressed() // synchronous recursion, not another user event
            }
            dispatcher.onBackPressed()
            assertEquals(1, f.committed)
            f.commitAction = { f.committed++ }
            dispatcher.onBackPressed() // separate ordinary Back is not debounced
            assertEquals(2, f.committed)
        } finally { f.close() }
    }

    @Test fun lifecycleStopRollsBackAndDisablesUntilFreshStart() {
        val f = Fixture()
        try {
            val dispatcher = f.first.onBackPressedDispatcher
            dispatcher.dispatchOnBackStarted(event(.7f))
            assertTrue(f.preview.active)
            f.first.stop()
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            assertFalse(dispatcher.hasEnabledCallbacks())
            assertEquals(0, f.committed)
            // The synthetic input, like its platform counterpart, must deliver
            // a terminal event before another predictive gesture can start.
            dispatcher.dispatchOnBackCancelled()
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            assertEquals(0, f.committed)
            assertEquals(0, f.first.fallbackCount)
            f.first.restart()
            assertTrue(dispatcher.hasEnabledCallbacks())
            dispatcher.dispatchOnBackStarted(event(.3f))
            assertEquals(PredictiveBackPreview(true, .3f, PredictiveBackEdge.LEFT), f.preview)
            dispatcher.onBackPressed()
            assertEquals(1, f.committed)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
        } finally { f.close() }
    }

    @Test fun lifecycleRestartBeforeInterruptedReleaseDoesNotCommit() {
        val f = Fixture()
        try {
            val dispatcher = f.first.onBackPressedDispatcher
            dispatcher.dispatchOnBackStarted(event(.7f))
            assertTrue(f.preview.active)
            f.first.stop()
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            assertFalse(dispatcher.hasEnabledCallbacks())
            f.first.restart()
            assertTrue(dispatcher.hasEnabledCallbacks())
            // A delayed release from the old gesture after restart must not
            // be reinterpreted as an ordinary Back on the now-eligible target.
            dispatcher.onBackPressed()
            assertEquals(0, f.committed)
            assertEquals(0, f.first.fallbackCount)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
            dispatcher.dispatchOnBackStarted(event(.4f))
            assertEquals(PredictiveBackPreview(true, .4f, PredictiveBackEdge.LEFT), f.preview)
            dispatcher.onBackPressed()
            assertEquals(1, f.committed)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
        } finally { f.close() }
    }

    @Test fun actualComponentDialogOwnsBackWithoutDispatchingBehindActivity() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var behind = 0
        activity.onBackPressedDispatcher.addCallback(activity, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { behind++ }
        })
        val dialog = ComponentDialog(activity)
        val content = FrameLayout(activity)
        var closed = 0
        var preview = PredictiveBackPreview.Idle
        val binding = AttachedPredictiveBackBinding(content,
            { PredictiveBackTarget(true, "dialog", true) }, { preview = it }, { closed++ })
        try {
            dialog.setContentView(content)
            dialog.show()
            // Robolectric schedules the real Dialog ViewRoot attach on the main
            // looper. Drain only bounded single tasks until that actual attachment,
            // not all delayed framework callbacks and not a simulated view owner.
            val looper = shadowOf(Looper.getMainLooper())
            repeat(24) {
                if (!content.isAttachedToWindow) looper.runOneTask()
            }
            assertTrue(content.isAttachedToWindow)
            assertTrue(checkNotNull(dialog.window).decorView.isAttachedToWindow)
            assertSame(dialog, content.findViewTreeOnBackPressedDispatcherOwner())
            binding.attach()
            val dispatcher = dialog.onBackPressedDispatcher
            assertTrue(dispatcher.hasEnabledCallbacks())
            dispatcher.dispatchOnBackStarted(event(.1f))
            dispatcher.dispatchOnBackProgressed(event(.7f))
            assertTrue(preview.active)
            dispatcher.onBackPressed()
            assertEquals(1, closed)
            assertEquals(0, behind)
            assertEquals(PredictiveBackPreview.Idle, preview)
            binding.dispose()
            activity.onBackPressedDispatcher.onBackPressed()
            assertEquals(1, behind)
            assertEquals(1, closed)
        } finally {
            binding.dispose()
            dialog.dismiss()
            controller.pause().stop().destroy()
        }
    }

    @Config(sdk = [28])
    @Test fun legacyApiOrdinaryPressDoesNotRequireProgress() {
        val f = Fixture()
        try {
            val dispatcher = f.first.onBackPressedDispatcher
            dispatcher.onBackPressed()
            assertEquals(1, f.committed)
            assertEquals(PredictiveBackPreview.Idle, f.preview)
        } finally { f.close() }
    }
}
