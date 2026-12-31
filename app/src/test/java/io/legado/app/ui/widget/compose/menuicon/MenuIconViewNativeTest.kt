package io.legado.app.ui.widget.compose.menuicon

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.time.Duration

/** Real ComposeView rendering using the existing project's native QA gate.
 * Does not stand in for Android first-frame/animated-image acceptance. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    qualifiers = "w320dp-h480dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MenuIconViewNativeTest {
    @Test fun fixedSquareAndRectFallbackAndOriginalColorWithoutNativeChildOrDuplicateAction() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val host = ComposeView(activity)
        root.addView(host, FrameLayout.LayoutParams(160, 128))
        activity.setContentView(root)
        var builtinSize = IntSize.Zero
        var localSize = IntSize.Zero
        var originalSize = IntSize.Zero
        var actions = 0
        val normal = Color(0xFF224466)
        val selected = Color(0xFF108840)
        val original = Color(0xFFAA4400)
        val colors = MenuIconColors(normal, selected)
        val fallback = MenuIcon.Painted(ColorPainter(Color.White))
        val missing = File(activity.cacheDir, "menu-icon-test-absent-" + System.nanoTime() + ".png")
        assertFalse(missing.exists())
        try {
            host.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    Row(Modifier.size(width = 160.dp, height = 128.dp).background(Color.White)) {
                        Box(
                            Modifier.size(48.dp)
                                .clickable { actions++ }
                                .semantics { contentDescription = "Menu owner" },
                            contentAlignment = Alignment.Center,
                        ) {
                            MenuIconView(
                                icon = fallback, selected = true, colors = colors, size = 24.dp,
                                modifier = Modifier.onSizeChanged { builtinSize = it },
                            )
                        }
                        MenuIconView(
                            icon = MenuIcon.Local(MenuIconLocalAsset(missing.absolutePath, "absent-v1"), fallback),
                            colors = colors, widthDp = 74.dp, heightDp = 102.dp,
                            scale = MenuIconScale.Crop,
                            modifier = Modifier.onSizeChanged { localSize = it },
                        )
                        MenuIconView(
                            icon = MenuIcon.Painted(ColorPainter(original), tintPolicy = BuiltinTint.Original),
                            selected = true, colors = colors, size = 24.dp,
                            scale = MenuIconScale.Inside,
                            modifier = Modifier.onSizeChanged { originalSize = it },
                        )
                    }
                }
            }
            repeat(12) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
                root.measure(View.MeasureSpec.makeMeasureSpec(160, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(128, View.MeasureSpec.EXACTLY))
                root.layout(0, 0, 160, 128)
            }
            assertEquals(IntSize(24, 24), builtinSize)
            assertEquals(IntSize(74, 102), localSize)
            assertEquals(IntSize(24, 24), originalSize)
            assertFalse(hasNativeImage(host))
            val semantics = checkNotNull(findRoot(host)).semanticsOwner.getAllSemanticsNodes(true)
            val actionNodes = semantics.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            assertEquals(1, actionNodes.size)
            val owner = actionNodes.single()
            assertTrue(owner.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().contains("Menu owner"))
            assertTrue(checkNotNull(owner.config.getOrNull(SemanticsActions.OnClick)?.action)())
            assertEquals(1, actions)

            // Builtin and fallback are actual Compose pixels, no placeholder
            // geometry shift; missing async asset's loading/error use same artwork.
            val pixels = Bitmap.createBitmap(160, 128, Bitmap.Config.ARGB_8888)
            try {
                root.draw(Canvas(pixels))
                assertEquals(selected.toArgb(), pixels.getPixel(24, 24))
                assertEquals(normal.toArgb(), pixels.getPixel(85, 51))
                assertEquals(original.toArgb(), pixels.getPixel(134, 12))
            } finally {
                pixels.recycle()
            }
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun hasNativeImage(view: View): Boolean =
        view is ImageView || (view is ViewGroup && (0 until view.childCount).any { hasNativeImage(view.getChildAt(it)) })

    private fun findRoot(view: View): ViewRootForTest? {
        if (view is ViewRootForTest) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findRoot(view.getChildAt(i))?.let { return it }
        }
        return null
    }
}
