package io.legado.app.ui.book.toc.rule

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.legado.app.R
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class TocRuleMenuNativeTest {
    @Test fun actualEditAndDeleteGlyphsHaveExactlyOneActionEach() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val host = ComposeView(activity)
        root.addView(host, FrameLayout.LayoutParams(72, 36))
        activity.setContentView(root)
        var edit = 0
        var delete = 0
        try {
            host.setContent {
                LegadoComposeTheme {
                    CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                        Row(Modifier.size(72.dp, 36.dp)) {
                            androidx.compose.foundation.layout.Box(Modifier.size(36.dp)) {
                                TocRuleRowIcon(R.drawable.ic_edit, R.string.edit) { edit++ }
                            }
                            androidx.compose.foundation.layout.Box(Modifier.size(36.dp)) {
                                TocRuleRowIcon(R.drawable.ic_clear_all, R.string.delete) { delete++ }
                            }
                        }
                    }
                }
            }
            repeat(24) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(72, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(36, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 72, 36)
            }
            assertFalse(hasImageView(host))
            val actions = roots(host).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }
                .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertEquals(2, actions.size)
            fun click(label: Int) {
                val description = activity.getString(label)
                val action = actions.single { it.config.getOrNull(SemanticsProperties.ContentDescription)
                    .orEmpty().contains(description) }
                assertTrue(checkNotNull(action.config.getOrNull(SemanticsActions.OnClick)?.action)())
            }
            click(R.string.edit)
            assertEquals(1, edit)
            assertEquals(0, delete)
            click(R.string.delete)
            assertEquals(1, edit)
            assertEquals(1, delete)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun hasImageView(view: View): Boolean =
        view is ImageView || (view is ViewGroup && (0 until view.childCount).any { hasImageView(view.getChildAt(it)) })

    private fun roots(view: View): List<ViewRootForTest> =
        if (view is ViewRootForTest) listOf(view)
        else if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else emptyList()
}
