package io.legado.app.ui.widget.compose.menuicon

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.activity.ComponentActivity
import androidx.activity.findViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import io.legado.app.R
import io.legado.app.help.config.AppConfig
import io.legado.app.ui.widget.ModernActionPopup
import io.legado.app.ui.widget.StrictPopupCloseReason
import io.legado.app.ui.widget.compose.AppManagementMenuAction
import io.legado.app.ui.widget.compose.AppManagementMoreActionButton
import io.legado.app.ui.widget.compose.LegadoComposeTheme
import io.legado.app.ui.widget.compose.LegadoResourceIcon
import io.legado.app.ui.widget.compose.LocalAppManagementMenuObserver
import io.legado.app.ui.widget.compose.rememberAppManagementPalette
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
class SecondaryMenuIconNativeTest {
    @Test fun actualAdaptiveAndCheckedSelectorRenderAsComposeWithoutImageView() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val host = ComposeView(activity)
        root.addView(host, FrameLayout.LayoutParams(96, 32))
        activity.setContentView(root)
        try {
            assertTrue(ContextCompat.getDrawable(activity, R.mipmap.launcher2) is AdaptiveIconDrawable)
            assertTrue(ContextCompat.getDrawable(activity, R.drawable.ic_bottom_books) is StateListDrawable)
            host.setContent {
                CompositionLocalProvider(LocalDensity provides Density(1f, 1f)) {
                    Row(Modifier.size(96.dp, 32.dp)) {
                        LegadoResourceIcon("launcher2", size = 32.dp)
                        rememberPackagedMenuIcon(R.drawable.ic_bottom_books, selected = false)?.let {
                            MenuIconView(it, size = 32.dp)
                        }
                        rememberPackagedMenuIcon(R.drawable.ic_bottom_books, selected = true)?.let {
                            MenuIconView(it, size = 32.dp)
                        }
                    }
                }
            }
            pump(root, 96, 32)
            assertFalse(hasImageView(host))
            val image = Bitmap.createBitmap(96, 32, Bitmap.Config.ARGB_8888)
            try {
                root.draw(Canvas(image))
                // Real actual resource glyphs, not blank/duplicate substitutes.
                fun region(start: Int) = IntArray(32 * 32).also { image.getPixels(it, 0, 32, start, 0, 32, 32) }
                val adaptive = region(0)
                val normal = region(32)
                val selected = region(64)
                fun expected(resource: Int, isSelected: Boolean): IntArray {
                    val reference = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    try {
                        val drawable = checkNotNull(ContextCompat.getDrawable(activity, resource)).mutate()
                        drawable.state = if (isSelected)
                            intArrayOf(android.R.attr.state_enabled, android.R.attr.state_checked, android.R.attr.state_selected)
                        else intArrayOf(android.R.attr.state_enabled)
                        drawable.setBounds(0, 0, 32, 32)
                        drawable.draw(Canvas(reference))
                        return IntArray(32 * 32).also { reference.getPixels(it, 0, 32, 0, 0, 32, 32) }
                    } finally { reference.recycle() }
                }
                fun assertResource(actual: IntArray, expected: IntArray) {
                    assertTrue(expected.any { it ushr 24 != 0 })
                    assertTrue(actual.any { it ushr 24 != 0 })
                    // Same genuine resource shape/colour. Small raster
                    // rounding differences are allowed, not a generic substitute.
                    assertTrue(actual.indices.count { actual[it] == expected[it] } >= actual.size * .95f)
                }
                assertResource(adaptive, expected(R.mipmap.launcher2, false))
                assertResource(normal, expected(R.drawable.ic_bottom_books, false))
                assertResource(selected, expected(R.drawable.ic_bottom_books, true))
                assertFalse(normal.contentEquals(selected))
            } finally { image.recycle() }
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun actualReducedMenuUsesItsOwnActivityBackOwner() = verifyReducedMenu(false)
    @Test fun actualReducedMenuUsesItsOwnNestedDialogBackOwner() = verifyReducedMenu(true)

    private fun verifyReducedMenu(nested: Boolean) {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val host = ComposeView(activity)
        host.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        root.addView(host, FrameLayout.LayoutParams(320, 480))
        activity.setContentView(root)
        val oldInk = AppConfig.isEInkMode
        var menuAnchor: View? = null
        var providerReads = 0
        var chosen = 0
        var disabledChosen = 0
        var parentDismissed = 0
        val leases = mutableListOf<Pair<Any, Boolean>>()
        try {
            AppConfig.isEInkMode = true
            val actual: @Composable () -> Unit = {
                val currentView = LocalView.current
                SideEffect { menuAnchor = currentView }
                val palette = rememberAppManagementPalette()
                CompositionLocalProvider(LocalAppManagementMenuObserver provides { token, active ->
                    leases.add(token to active)
                }) {
                    Box(Modifier.size(240.dp, 180.dp)) {
                        AppManagementMoreActionButton(
                            actionsProvider = {
                                providerReads++
                                listOf(
                                    AppManagementMenuAction("actual checked", checked = true, onClick = {
                                        assertTrue("action must run while exact lease active", leases.last().second)
                                        chosen++
                                    }),
                                    AppManagementMenuAction("actual disabled", enabled = false, onClick = { disabledChosen++ }),
                                )
                            },
                            palette = palette,
                            contentDescription = "actual more",
                        )
                    }
                }
            }
            host.setContent {
                LegadoComposeTheme {
                    if (nested) Dialog(onDismissRequest = { parentDismissed++ }) { actual() }
                    else actual()
                }
            }
            pump(root, 320, 480)
            val anchor = checkNotNull(menuAnchor)
            val anchorRoot = anchor.rootView
            if (nested) assertNotSame(activity.window.decorView, anchorRoot)
            assertFalse(hasImageView(anchor))
            fun nodes() = roots(checkNotNull(menuAnchor).rootView).flatMap { it.semanticsOwner.getAllSemanticsNodes(true) }
            fun button() = nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription)
                .orEmpty().contains("actual more") && it.config.getOrNull(SemanticsActions.OnClick)!=null }
            fun action(text: String) = nodes().firstOrNull {
                it.config.getOrNull(SemanticsProperties.Text)?.any { value -> value.text == text } == true
            }
            assertTrue(checkNotNull(button().config.getOrNull(SemanticsActions.OnClick)?.action)())
            pump(root, 320, 480)
            assertEquals(1, providerReads)
            assertNotNull(action("actual checked"))
            assertNotNull(action("actual disabled"))
            assertEquals(1, leases.size)
            assertTrue(leases.single().second)
            // The real merged accessibility row must carry both its label
            // and disabled marker on one owner; an unlabeled disabled outer
            // card plus a separately exposed text child is not sufficient.
            val disabledRows = nodes().filter {
                it.config.getOrNull(SemanticsProperties.Text)?.any { text -> text.text == "actual disabled" } == true &&
                    SemanticsProperties.Disabled in it.config
            }
            assertEquals("one actual labeled disabled row; semantics=${nodes().map { it.config.toString() }}",
                1, disabledRows.size)
            val disabled = disabledRows.single()
            assertNotNull("actual disabled row semantics", disabled.config.getOrNull(SemanticsProperties.Disabled))
            assertNull("disabled row must not expose a click action", disabled.config.getOrNull(SemanticsActions.OnClick))
            assertEquals(0, disabledChosen)
            val firstNode = checkNotNull(action("actual checked"))
            val firstClick = checkNotNull(firstNode.config.getOrNull(SemanticsActions.OnClick)?.action)
            // Claim before Back: the still-queued strict action must be cancelled.
            assertTrue(firstClick())
            checkNotNull(anchor.findViewTreeOnBackPressedDispatcherOwner()).onBackPressedDispatcher.onBackPressed()
            pump(root, 320, 480)
            assertNull(action("actual checked"))
            assertEquals(0, parentDismissed)
            assertEquals(0, chosen)
            assertEquals(2, leases.size)
            assertSame(leases[0].first, leases[1].first)
            assertFalse(leases[1].second)
            assertTrue(checkNotNull(button().config.getOrNull(SemanticsActions.OnClick)?.action)())
            pump(root, 320, 480)
            assertEquals(2, providerReads)
            // Compose owns the stale semantics closure, which is not callable
            // after its Modifier node detaches. The actual strict dispatcher
            // is exercised separately below, without a detached framework node.
            assertFalse("old accessibility owner must be detached", firstNode.layoutInfo.isAttached)
            assertTrue(nodes().none { it.layoutInfo === firstNode.layoutInfo })
            assertNotSame(leases[0].first, leases.last().first)
            assertEquals(0, chosen)
            assertTrue(leases.last().second)
            val checked = checkNotNull(action("actual checked"))
            val selectedNode = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.Selected) == true &&
                it.config.getOrNull(SemanticsActions.OnClick) != null } ?: checked
            val secondClick = checkNotNull(selectedNode.config.getOrNull(SemanticsActions.OnClick)?.action)
            assertTrue(secondClick())
            secondClick() // Double semantics invocation before main-loop dispatch.
            pump(root, 320, 480)
            assertEquals(1, chosen)
            assertEquals(0, disabledChosen)
            assertEquals(0, parentDismissed)
            assertNull(action("actual checked"))
            assertEquals(4, leases.size)
            assertSame(leases[2].first, leases[3].first)
            assertFalse(leases[3].second)

            if (!nested) {
                val priorButtonBounds = button().boundsInWindow
                assertTrue(checkNotNull(button().config.getOrNull(SemanticsActions.OnClick)?.action)())
                pump(root, 320, 480)
                assertEquals(3, providerReads)
                val detachNode = checkNotNull(action("actual checked"))
                val detachClick = checkNotNull(detachNode.config.getOrNull(SemanticsActions.OnClick)?.action)
                assertTrue(detachClick())
                root.removeView(host)
                pump(root, 320, 480)
                assertEquals(1, chosen)
                assertEquals(6, leases.size)
                assertSame(leases[4].first, leases[5].first)
                assertFalse(leases[5].second)
                assertFalse("host must actually detach", host.isAttachedToWindow)
                assertFalse("non-pooled host must dispose its old composition", host.hasComposition)
                // Reattach with an explicit real layout change so the test does
                // not depend upon the framework re-emitting unchanged coordinates.
                menuAnchor = null
                root.addView(host, FrameLayout.LayoutParams(319, 480).apply { leftMargin = 1 })
                pump(root, 320, 480)
                val currentAnchor = checkNotNull(menuAnchor)
                assertTrue("new composition anchor must actually be attached", currentAnchor.isAttachedToWindow)
                assertSame(activity, currentAnchor.findViewTreeOnBackPressedDispatcherOwner())
                val currentButton = button()
                assertTrue(currentButton.layoutInfo.isAttached)
                val currentBounds = currentButton.boundsInWindow
                assertTrue("new action requires finite nonempty geometry", currentBounds.left.isFinite() &&
                    currentBounds.top.isFinite() && currentBounds.width > 0 && currentBounds.height > 0)
                assertNotEquals("real reattached placement must move", priorButtonBounds, currentBounds)
                assertTrue(checkNotNull(currentButton.config.getOrNull(SemanticsActions.OnClick)?.action)())
                pump(root, 320, 480)
                assertFalse("detached accessibility owner must not survive reattach", detachNode.layoutInfo.isAttached)
                assertTrue(nodes().none { it.layoutInfo === detachNode.layoutInfo })
                assertEquals("new attachment must enter actual action provider", 4, providerReads)
                assertEquals("new attachment must obtain its own active lease", 7, leases.size)
                assertNotSame(leases[4].first, leases.last().first)
                pump(root, 320, 480)
                assertEquals(1, chosen)
                assertTrue(leases.last().second)
                assertNotNull(action("actual checked"))
                checkNotNull(checkNotNull(menuAnchor).findViewTreeOnBackPressedDispatcherOwner()).onBackPressedDispatcher.onBackPressed()
                pump(root, 320, 480)
                assertEquals(8, leases.size)
                assertSame(leases[6].first, leases[7].first)
                assertFalse(leases[7].second)
            }
        } finally {
            AppConfig.isEInkMode = oldInk
            controller.pause().stop().destroy()
        }
    }

    @Test fun actualStrictHandleRejectsLateActionsAcrossBackAndDetach() {
        assumeTrue(System.getProperty("native.qa.resources.enabled") == "true")
        RuntimeEnvironment.getApplication().injectAsAppCtx()
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val root = FrameLayout(activity)
        val host = ComposeView(activity)
        root.addView(host, FrameLayout.LayoutParams(320, 480))
        activity.setContentView(root)
        var anchor: View? = null
        var currentOwner: Any? = null
        var chosen = 0
        val closures = mutableListOf<Pair<Any, StrictPopupCloseReason>>()
        data class Opened(val token: Any, val action: ModernActionPopup.Action, val handle: ModernActionPopup.Handle)
        val oldInk = AppConfig.isEInkMode
        try {
            AppConfig.isEInkMode = true
            host.setContent {
                LegadoComposeTheme {
                    val actualView = LocalView.current
                    SideEffect { anchor = actualView }
                    Box(Modifier.size(240.dp, 180.dp))
                }
            }
            pump(root, 320, 480)
            fun open(): Opened {
                assertNull(currentOwner)
                val attached = checkNotNull(anchor)
                assertTrue(attached.isAttachedToWindow)
                val location = IntArray(2).also(attached::getLocationInWindow)
                val token = Any()
                currentOwner = token
                val action = ModernActionPopup.Action("strict action", invoke = {
                    assertSame("exact lease held through the real callback", token, currentOwner)
                    chosen++
                })
                val handle = checkNotNull(ModernActionPopup.show(
                    anchorHost = attached,
                    anchorBoundsInWindow = IntRect(location[0] + 8, location[1] + 8,
                        location[0] + 56, location[1] + 56),
                    actions = listOf(action),
                    onClosed = { reason ->
                        assertSame("only current lease can close", token, currentOwner)
                        currentOwner = null
                        closures.add(token to reason)
                    },
                    canDispatch = { currentOwner === token },
                ))
                pump(root, 320, 480)
                assertTrue(handle.isShowing)
                assertTrue(handle.hasAttachedOverlay)
                return Opened(token, action, handle)
            }

            val oldBack = open()
            oldBack.handle.dispatchStrict(oldBack.action)
            checkNotNull(checkNotNull(anchor).findViewTreeOnBackPressedDispatcherOwner())
                .onBackPressedDispatcher.onBackPressed()
            pump(root, 320, 480)
            assertEquals(0, chosen)
            assertEquals(listOf(oldBack.token to StrictPopupCloseReason.Cancelled), closures)
            assertFalse(oldBack.handle.hasAttachedOverlay)

            val freshBack = open()
            oldBack.handle.dispatchStrict(oldBack.action)
            pump(root, 320, 480)
            assertEquals(0, chosen)
            assertEquals(1, closures.size)
            assertSame(freshBack.token, currentOwner)
            assertTrue(freshBack.handle.isShowing)
            freshBack.handle.dispatchStrict(freshBack.action)
            freshBack.handle.dispatchStrict(freshBack.action)
            pump(root, 320, 480)
            assertEquals(1, chosen)
            assertEquals(listOf(oldBack.token to StrictPopupCloseReason.Cancelled,
                freshBack.token to StrictPopupCloseReason.Selected), closures)
            assertNull(currentOwner)

            val oldDetach = open()
            oldDetach.handle.dispatchStrict(oldDetach.action)
            root.removeView(host)
            pump(root, 320, 480)
            assertEquals(1, chosen)
            assertEquals(3, closures.size)
            assertEquals(oldDetach.token to StrictPopupCloseReason.Detached, closures.last())
            assertFalse(oldDetach.handle.hasAttachedOverlay)
            assertNull(currentOwner)
            root.addView(host, FrameLayout.LayoutParams(320, 480))
            pump(root, 320, 480)

            val freshDetach = open()
            oldDetach.handle.dispatchStrict(oldDetach.action)
            pump(root, 320, 480)
            assertEquals(1, chosen)
            assertEquals(3, closures.size)
            assertSame(freshDetach.token, currentOwner)
            assertTrue(freshDetach.handle.isShowing)
            freshDetach.handle.dispatchStrict(freshDetach.action)
            freshDetach.handle.dispatchStrict(freshDetach.action)
            pump(root, 320, 480)
            assertEquals(2, chosen)
            assertEquals(4, closures.size)
            assertEquals(freshDetach.token to StrictPopupCloseReason.Selected, closures.last())
            assertFalse(freshDetach.handle.hasAttachedOverlay)
            assertNull(currentOwner)
        } finally {
            AppConfig.isEInkMode = oldInk
            controller.pause().stop().destroy()
        }
    }

    private fun pump(root: View, width: Int, height: Int) {
        repeat(24) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
        }
    }

    private fun hasImageView(view: View): Boolean =
        view is ImageView || (view is ViewGroup && (0 until view.childCount).any { hasImageView(view.getChildAt(it)) })

    private fun roots(view: View): List<ViewRootForTest> =
        if (view is ViewRootForTest) listOf(view)
        else if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) }
        else emptyList()
}
