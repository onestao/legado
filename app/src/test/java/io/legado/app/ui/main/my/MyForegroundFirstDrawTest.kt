package io.legado.app.ui.main.my

import android.app.Application
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import io.legado.app.R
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
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Duration

/** Actual parent/child ComposeViews with the production shared-header host,
 * real pinned Miuix behavior and authored native layout. No dummy second
 * behavior, hidden duplicate header, or fabricated first-draw readiness. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE, qualifiers = "w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MyForegroundFirstDrawTest {
    @Before fun requireRealResources() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
    }

    private fun measure(root: LinearLayout) {
        root.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 320, 640)
    }

    private fun oneRealFrame() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    @Test fun firstAllowedDrawOwnsOneMeasuredHeaderAndSharedActualBehavior() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setTheme(R.style.AppTheme_Light)
        val root = LayoutInflater.from(activity).inflate(R.layout.fragment_my_config, null) as LinearLayout
        val anchor = root.findViewById<FrameLayout>(R.id.my_settings_header_anchor)
        val bodyAnchor = root.findViewById<FrameLayout>(R.id.my_settings_body_anchor)
        activity.setContentView(root)
        val body = ComposeView(activity).apply {
            id = R.id.settings_overview_content_compose
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        }
        var bodyBehavior: ScrollBehavior? = null
        var headerBehavior: ScrollBehavior? = null
        var firstCommits = 0
        val disposed = mutableListOf<String>()
        val state = TopAppBarState(-Float.MAX_VALUE, 0f, 0f)
        val host = MySharedHeaderHost<ScrollBehavior>(
            anchor, R.id.my_settings_header_compose,
            content = { actual, _ ->
                TopAppBar(title = "My", largeTitle = "My", scrollBehavior = actual, defaultWindowInsetsPadding = false)
                SideEffect { headerBehavior = actual }
                DisposableEffect(Unit) { onDispose { disposed += "header" } }
            },
            firstCommit = { firstCommits++ }
        )
        bodyAnchor.addView(body)
        try {
            body.setContent {
                MiuixTheme {
                    val actual = MiuixScrollBehavior(state = state)
                    val parent = rememberCompositionContext()
                    SideEffect {
                        bodyBehavior = actual
                        host.publish(parent, actual)
                    }
                    DisposableEffect(Unit) { onDispose { disposed += "body" } }
                    Box(Modifier.fillMaxSize().nestedScroll(actual.nestedScrollConnection))
                }
            }
            measure(root)
            var decision = myFirstDrawDecision(true, host.isMeasured() && body.isLaidOut && !body.isLayoutRequested, 2)
            if (decision == MyFirstDrawDecision.DEFER_SPLIT) {
                // One genuine permitted traversal. The next incomplete result
                // would fall back, not count as an accepted split first frame.
                oneRealFrame()
                measure(root)
                decision = myFirstDrawDecision(true, host.isMeasured() && body.isLaidOut && !body.isLayoutRequested, 1)
            }
            assertEquals(MyFirstDrawDecision.READY, decision)
            assertEquals(1, firstCommits)
            assertSame(bodyBehavior, headerBehavior)
            assertSame(state, bodyBehavior!!.state)
            assertSame(bodyBehavior!!.nestedScrollConnection, headerBehavior!!.nestedScrollConnection)
            assertEquals(1, anchor.childCount)
            val header = host.view!!
            assertSame(header, anchor.getChildAt(0))
            assertEquals(header.height, anchor.height)
            assertTrue(header.height > 0)
            assertEquals(anchor.bottom, bodyAnchor.top)
            assertEquals(bodyAnchor.height, body.height)
            assertEquals(1, bodyAnchor.childCount)
            // Real Miuix offset change must resize the same authored header.
            val expanded = anchor.height
            state.heightOffset = state.heightOffsetLimit
            oneRealFrame()
            measure(root)
            assertSame(header, host.view)
            assertEquals(1, firstCommits)
            assertTrue("actual header must shrink when collapsed", anchor.height < expanded)
            assertEquals(anchor.bottom, bodyAnchor.top)
            host.retire()
            assertEquals(0, anchor.childCount)
            assertEquals(listOf("header"), disposed)
            bodyAnchor.removeView(body)
            body.disposeComposition()
            assertEquals(listOf("header", "body"), disposed)
        } finally {
            host.retire()
            bodyAnchor.removeView(body)
            body.disposeComposition()
            controller.destroy()
        }
    }
}
